package com.sgcc.seguimientocuentas.cdc.adapter.in;

import com.sgcc.seguimientocuentas.cdc.application.CdcEventService;
import com.sgcc.seguimientocuentas.common.basedatos.BaseDatosPerfiles;
import com.sgcc.seguimientocuentas.contratos.application.ContratoResumenIndex;
import io.debezium.engine.DebeziumEngine;
import io.debezium.engine.ChangeEvent;
import io.debezium.engine.format.Json;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Properties;

/**
 * El oido del sistema sobre el WAL de PostgreSQL.
 *
 * El motor Debezium corre en su propio hilo daemon y se reinicia con espera creciente cada vez que
 * cae. Antes de volver a escuchar recarga el indice desde la base: lo que paso mientras el motor
 * estuvo fuera ya no lo trae el WAL, y asi el indice no necesita ninguna reconciliacion periodica.
 * Requiere wal_level = logical. Se apaga con cdc.enabled=false.
 *
 * La conexion no es fija: sale del perfil activo de {@link BaseDatosPerfiles}, asi que cuando la
 * configuracion cambia de base el motor se cierra y vuelve a arrancar contra el destino nuevo
 * (ver {@link #reconectar()}). El resto de los ajustes de Debezium (esquemas, tablas, slot) son
 * los mismos en los dos perfiles.
 */
@Component
@ConditionalOnProperty(name = "cdc.enabled", havingValue = "true", matchIfMissing = true)
public class CDCListener {

    private static final Logger log = LoggerFactory.getLogger(CDCListener.class);

    private static final long ESPERA_BASE_MS = 5_000;
    private static final long ESPERA_MAXIMA_MS = 60_000;
    private static final long CONEXION_ESTABLE_MS = 60_000;

    private final CdcEventService cdcEventService;
    private final ContratoResumenIndex indice;
    private final BaseDatosPerfiles perfiles;

    @Value("${debezium.topic.prefix}")
    private String topicPrefix;

    @Value("${debezium.slot.name}")
    private String slotName;

    @Value("${debezium.plugin.name}")
    private String pluginName;

    @Value("${debezium.schema.include.list}")
    private String schemaList;

    @Value("${debezium.table.include.list}")
    private String tableList;

    @Value("${debezium.snapshot.mode}")
    private String snapshotMode;

    @Value("${debezium.heartbeat.interval.ms}")
    private String heartbeatInterval;

    @Value("${debezium.publication.autocreate.mode}")
    private String publicationAutocreateMode;

    @Value("${debezium.engine.name}")
    private String engineName;

    @Value("${debezium.connector.class}")
    private String connectorClass;

    @Value("${debezium.bootstrap.servers}")
    private String bootstrapServers;

    /** Protege el ciclo de vida del motor: quien cambia la base cierra el motor bajo este candado. */
    private final Object candado = new Object();

    private volatile DebeziumEngine<ChangeEvent<String, String>> engine;
    private volatile boolean detenido;

    /** Se sube en cada cambio de base para que el hilo sepa que el motor que corre quedo viejo. */
    private volatile long generacion;

    public CDCListener(CdcEventService cdcEventService, ContratoResumenIndex indice,
                       BaseDatosPerfiles perfiles) {
        this.cdcEventService = cdcEventService;
        this.indice = indice;
        this.perfiles = perfiles;
    }

    /**
     * El indice se lleno en su propio @PostConstruct, y Spring lo construye antes que a este bean
     * porque depende de el: el motor nunca alcanza a parchear un indice vacio.
     */
    @PostConstruct
    public void start() {
        reportarCoberturaDeTablas();
        Thread hilo = new Thread(this::escuchar, "contrato-cdc");
        hilo.setDaemon(true);
        hilo.start();
    }

    /**
     * Cierra el motor en marcha para que el hilo lo vuelva a construir con la base activa.
     * No espera a que arranque el nuevo: solo garantiza que el viejo dejo de traer eventos.
     */
    public void reconectar() {
        synchronized (candado) {
            generacion++;
            cerrarMotor();
            log.info("CDC: cambio de base solicitado, el motor volvera a escuchar contra el perfil {}",
                    perfiles.activa());
        }
    }

    private void escuchar() {
        long espera = ESPERA_BASE_MS;
        while (!detenido) {
            long generacionLeida;
            DebeziumEngine<ChangeEvent<String, String>> motor;
            BaseDatosPerfiles.Conexion conexion;
            synchronized (candado) {
                if (detenido) {
                    return;
                }
                // La generacion se lee junto al destino para que el motor siempre salga pareado
                // con ella: si alguien cambia la base despues, el cambio se detecta abajo.
                generacionLeida = generacion;
                conexion = perfiles.conexionActiva();
                motor = construirMotor(conexion);
                engine = motor;
            }
            log.info("Motor CDC en marcha: {}:{} / {}", conexion.host(), conexion.puerto(), conexion.base());

            long inicio = System.currentTimeMillis();
            try {
                motor.run();
            } catch (Exception e) {
                log.warn("El motor CDC se detuvo: {}", e.getMessage());
            } finally {
                synchronized (candado) {
                    cerrarMotor();
                }
            }
            if (detenido) {
                return;
            }

            // Cambio de base: no hay espera ni recarga, porque quien cambio la base ya recargo el
            // indice contra el destino nuevo y este motor quedo escuchando al anterior.
            if (generacion != generacionLeida) {
                espera = ESPERA_BASE_MS;
                continue;
            }

            if (System.currentTimeMillis() - inicio > CONEXION_ESTABLE_MS) {
                espera = ESPERA_BASE_MS;
            }
            if (!esperarHastaCambio(espera, generacionLeida)) {
                return;
            }
            if (generacion != generacionLeida) {
                // El cambio llego mientras el motor estaba caido: se arranca de nuevo sin esperar
                // mas y sin recargar otra vez el indice, que quien cambio la base ya lo hizo.
                espera = ESPERA_BASE_MS;
                continue;
            }
            espera = Math.min(espera * 2, ESPERA_MAXIMA_MS);
            recargarIndice();
        }
    }

    /**
     * Duerme el tiempo de espera, pero despierta apenas cambie la base: el switch no tiene por
     * que esperar la espera completa del reintento para que el CDC escuche el destino nuevo.
     *
     * @return {@code false} si el hilo fue interrumpido o el sistema se esta parando.
     */
    private boolean esperarHastaCambio(long millis, long generacionLeida) {
        long fin = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < fin) {
            if (detenido) {
                return false;
            }
            if (generacion != generacionLeida) {
                return true;
            }
            long tramo = Math.min(fin - System.currentTimeMillis(), 500);
            if (tramo <= 0) {
                break;
            }
            if (!dormir(tramo)) {
                return false;
            }
        }
        return !detenido;
    }

    private boolean dormir(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void recargarIndice() {
        try {
            indice.cargar();
            log.info("Indice recargado despues de la caida del CDC; el motor vuelve a escuchar desde el WAL");
        } catch (Exception e) {
            log.warn("No se pudo recargar el indice: {}", e.getMessage());
        }
    }

    private DebeziumEngine<ChangeEvent<String, String>> construirMotor(BaseDatosPerfiles.Conexion conexion) {
        Properties props = new Properties();
        props.setProperty("name", engineName);
        props.setProperty("connector.class", connectorClass);
        props.setProperty("database.hostname", conexion.host());
        props.setProperty("bootstrap.servers", bootstrapServers);
        // Cada base tiene su propio LSN, asi que cada perfil guarda sus offsets aparte.
        props.setProperty("offset.storage.file.filename", conexion.offsets());
        props.setProperty("database.port", conexion.puerto());
        props.setProperty("database.user", conexion.usuario());
        props.setProperty("database.password", conexion.password());
        props.setProperty("database.dbname", conexion.base());
        props.setProperty("topic.prefix", topicPrefix);
        props.setProperty("slot.name", slotName);
        props.setProperty("plugin.name", pluginName);
        props.setProperty("schema.include.list", schemaList);
        props.setProperty("table.include.list", tableList);
        props.setProperty("snapshot.mode", snapshotMode);
        props.setProperty("heartbeat.interval.ms", heartbeatInterval);
        props.setProperty("publication.autocreate.mode", publicationAutocreateMode);
        props.setProperty("errors.log.enable", "true");
        props.setProperty("errors.tolerance", "all");

        return DebeziumEngine.create(Json.class)
                .using(props)
                .notifying(this::handleChangeEvent)
                .build();
    }

    /**
     * Lo que la proyeccion necesita frente a lo que Debezium trae: si falta una tabla, el indice se
     * desfasaria en silencio, asi que se avisa apenas se enciende el motor.
     */
    private void reportarCoberturaDeTablas() {
        log.info("========================================");
        log.info("CDC LISTENER INICIADO");
        log.info("Tablas monitoreadas: {}", tableList);
        List<String> faltantes = ContratoResumenIndex.tablasRequeridas().stream()
                .filter(tabla -> !tableList.contains(tabla))
                .toList();
        if (faltantes.isEmpty()) {
            log.info("Cobertura completa: las {} tablas que necesita la proyeccion estan en el log",
                    ContratoResumenIndex.tablasRequeridas().size());
        } else {
            log.warn("Faltan en debezium.table.include.list (el indice no se enterara de estos cambios): {}",
                    String.join(", ", faltantes));
            log.warn("Agreguelas tambien a la publicacion: ALTER PUBLICATION dbz_publication ADD TABLE ...");
        }
        log.info("========================================");
    }

    private void handleChangeEvent(ChangeEvent<String, String> recordChangeEvent) {
        cdcEventService.procesarEvento(recordChangeEvent.destination(), recordChangeEvent.value());
    }

    private void cerrarMotor() {
        DebeziumEngine<ChangeEvent<String, String>> actual = engine;
        if (actual != null) {
            engine = null;
            try {
                actual.close();
            } catch (Exception e) {
                log.warn("Al cerrar el motor CDC: {}", e.getMessage());
            }
        }
    }

    @PreDestroy
    public void stop() {
        synchronized (candado) {
            detenido = true;
            generacion++;
            cerrarMotor();
        }
        log.info("CDC Listener detenido");
    }
}
