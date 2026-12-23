package com.sgcc.seguimientocuentas.cdc.adapter.in;

import com.sgcc.seguimientocuentas.cdc.application.CdcEventService;
import com.sgcc.seguimientocuentas.common.basedatos.BaseDatosPerfiles;
import com.sgcc.seguimientocuentas.contratos.application.ContratoResumenIndex;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.postgresql.PGConnection;
import org.postgresql.replication.LogSequenceNumber;
import org.postgresql.replication.PGReplicationStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Un unico lector serial para ambos perfiles. La preparacion y el WAL usan la misma sesion. */
@Component
@ConditionalOnProperty(name = "cdc.enabled", havingValue = "true", matchIfMissing = true)
public class CDCListener {
    private static final Logger log = LoggerFactory.getLogger(CDCListener.class);
    /** Cada cuantos segundos se confirma la posicion WAL aunque no haya llegado ningun cambio. */
    private static final long CONFIRMACION_NANOS = TimeUnit.SECONDS.toNanos(10);
    private final CdcEventService eventos;
    private final ContratoResumenIndex indice;
    private final BaseDatosPerfiles perfiles;
    private final Thread lector = new Thread(this::escuchar, "contrato-cdc");
    private volatile boolean detenido;

    @Value("${cdc.slot:contratistas_slot}")
    private String slot;

    @Value("${cdc.publicacion:dbz_publication}")
    private String publicacion;

    /**
     * Ranura temporal (TEMPORARY): se elimina sola al cerrarse la sesion y no retiene WAL
     * despues de desconectar. Es lo que pide el administrador de BD mientras el aplicativo
     * corre en la maquina local; reconectar obliga a reabrirla y a recargar el indice.
     */
    @Value("${cdc.slot-temporal:false}")
    private boolean slotTemporal;

    public CDCListener(CdcEventService eventos, ContratoResumenIndex indice, BaseDatosPerfiles perfiles) {
        this.eventos = eventos;
        this.indice = indice;
        this.perfiles = perfiles;
    }

    @PostConstruct
    public void start() {
        if ((!slotTemporal && !slot.matches("[a-z0-9_]{1,63}")) || !publicacion.matches("[a-z_][a-z0-9_]{0,62}")) {
            throw new IllegalArgumentException("Nombre de ranura o publicacion no valido");
        }
        lector.setDaemon(true);
        lector.start();
    }

    private void escuchar() {
        int demora = 5;
        while (!detenido) {
            long version = perfiles.generacion();
            try (Connection conexion = abrir(perfiles.conexionActiva())) {
                if (!vigente(version)) continue;
                Preparacion preparacion = preparar(conexion);
                // Capturar la posicion antes de cargar para incluir cambios concurrentes.
                synchronized (this) {
                    if (!vigente(version)) continue;
                    indice.cargar();
                }
                try (PGReplicationStream flujo = conexion.unwrap(PGConnection.class).getReplicationAPI()
                        .replicationStream().logical().withSlotName(preparacion.ranura())
                        .withStartPosition(preparacion.inicio())
                        .withSlotOption("proto_version", 1).withSlotOption("publication_names", publicacion)
                        .withStatusInterval(10, TimeUnit.SECONDS).start()) {
                    log.info("Leyendo WAL de SUPERVISA en el perfil {}", perfiles.activa());
                    demora = 5;
                    consumir(flujo, version);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                if (!vigente(version)) continue;
                log.warn("CDC desconectado, nuevo intento en {} s: {}", demora, e.getMessage());
                synchronized (this) {
                    try {
                        if (vigente(version)) wait(demora * 1000L);
                    } catch (InterruptedException interrumpido) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                demora = Math.min(60, demora * 2);
            }
        }
    }

    private boolean vigente(long version) {
        return !detenido && version == perfiles.generacion();
    }

    private static Connection abrir(BaseDatosPerfiles.Conexion c) throws SQLException {
        Properties p = new Properties();
        p.setProperty("user", c.usuario());
        p.setProperty("password", c.password());
        p.setProperty("replication", "database");
        p.setProperty("preferQueryMode", "simple");
        p.setProperty("assumeMinServerVersion", "10");
        p.setProperty("ApplicationName", "ge-cor-cdc");
        p.setProperty("connectTimeout", "10");
        p.setProperty("tcpKeepAlive", "true");
        return DriverManager.getConnection("jdbc:postgresql://" + c.host() + ":" + c.puerto() + "/" + c.base(), p);
    }

    private Preparacion preparar(Connection conexion) throws SQLException {
        try (Statement sql = conexion.createStatement()) {
            sql.execute("SET DateStyle TO ISO, YMD");
            var faltantes = new HashSet<>(ContratoResumenIndex.tablasRequeridas());
            boolean existe;
            try (var r = sql.executeQuery("SELECT 1 FROM pg_publication WHERE pubname = '" + publicacion + "'")) {
                existe = r.next();
            }
            if (existe) {
                try (var r = sql.executeQuery("SELECT schemaname, tablename FROM pg_publication_tables "
                        + "WHERE pubname = '" + publicacion + "'")) {
                    while (r.next()) faltantes.remove(r.getString(1) + "." + r.getString(2));
                }
                if (!faltantes.isEmpty()) throw new SQLException("Faltan tablas en " + publicacion + ": " + faltantes);
            } else {
                sql.execute("CREATE PUBLICATION " + publicacion + " FOR TABLE " + String.join(", ", faltantes));
            }
            String ranura;
            if (slotTemporal) {
                // Ranura unica por conexion: TEMPORARY la borra el servidor al morir la sesion,
                // no deja restos si el proceso cae y no retiene WAL cuando el lector se desconecta.
                ranura = ranuraTemporal();
                conexion.unwrap(PGConnection.class).getReplicationAPI().createReplicationSlot()
                        .logical().withSlotName(ranura).withTemporaryOption().withOutputPlugin("pgoutput").make();
                log.info("Ranura temporal {} abierta en {}", ranura, conexion.getCatalog());
            } else {
                try (var r = sql.executeQuery("SELECT plugin, database, active FROM pg_replication_slots "
                        + "WHERE slot_name = '" + slot + "'")) {
                    existe = r.next();
                    if (existe && (!"pgoutput".equals(r.getString(1)) || !conexion.getCatalog().equals(r.getString(2))
                            || r.getBoolean(3))) {
                        throw new SQLException("Ranura ocupada o incompatible: " + slot);
                    }
                }
                if (!existe) {
                    conexion.unwrap(PGConnection.class).getReplicationAPI().createReplicationSlot()
                            .logical().withSlotName(slot).withOutputPlugin("pgoutput").make();
                }
                ranura = slot;
            }
            try (var r = sql.executeQuery("IDENTIFY_SYSTEM")) {
                if (!r.next()) throw new SQLException("No se obtuvo la posicion WAL");
                return new Preparacion(LogSequenceNumber.valueOf(r.getString(3)), ranura);
            }
        }
    }

    /** Posicion WAL de partida y nombre de la ranura que quedo abierta en esta sesion. */
    private record Preparacion(LogSequenceNumber inicio, String ranura) {}

    /**
     * Nombre de ranura temporal: unico por conexion y valido para PostgreSQL (minusculas,
     * digitos y guion bajo, maximo 63 caracteres), para que dos reconexiones nunca choquen.
     */
    static String ranuraTemporal() {
        return "gecor_cdc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private void consumir(PGReplicationStream flujo, long version) throws SQLException, InterruptedException {
        PgOutput decoder = new PgOutput(eventos);
        long ultimoConfirme = System.nanoTime();
        while (vigente(version)) {
            ByteBuffer mensaje = flujo.readPending();
            if (mensaje == null) {
                if (flujo.isClosed()) throw new SQLException("Se cerro el flujo de replicacion");
                Thread.sleep(20);
            } else {
                synchronized (this) {
                    if (!vigente(version)) return;
                    LogSequenceNumber fin = decoder.recibir(mensaje);
                    if (fin != null) {
                        flujo.setAppliedLSN(fin);
                        flujo.setFlushedLSN(fin);
                    }
                }
            }
            // Mientras no lleguen cambios de las tablas publicadas no hay COMMIT que confirmar,
            // pero el keepalive del servidor ya avanza getLastReceiveLSN(): sin avisar esa
            // posicion cada pocos segundos el servidor retiene el WAL aunque el lector este
            // conectado (indicacion del administrador de BD del 22/12/2026).
            if (System.nanoTime() - ultimoConfirme >= CONFIRMACION_NANOS) {
                flujo.setAppliedLSN(flujo.getLastReceiveLSN());
                flujo.setFlushedLSN(flujo.getLastReceiveLSN());
                flujo.forceUpdateStatus();
                ultimoConfirme = System.nanoTime();
            }
        }
    }

    /** Espera cualquier parche en curso. El mismo hilo cierra el flujo viejo antes de abrir otro. */
    public synchronized void reconectar() {
        notifyAll();
    }

    @PreDestroy
    public void stop() {
        detenido = true;
        lector.interrupt();
    }
}
