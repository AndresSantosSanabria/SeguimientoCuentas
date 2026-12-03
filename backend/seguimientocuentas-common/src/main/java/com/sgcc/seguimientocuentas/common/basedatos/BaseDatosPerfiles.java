package com.sgcc.seguimientocuentas.common.basedatos;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Los dos perfiles de base de datos entre los que puede apuntar el sistema.
 *
 * Cada perfil es completo: trae por separado la conexion JDBC (la que usa el backend para
 * consultar) y la de Debezium (la que usa el CDC para escuchar el WAL), de modo que el mismo
 * cambio de switch mueve las dos cosas al mismo destino.
 *
 * <ul>
 *   <li>Perfil A: las variables {@code SUPERVISA_DB_*} y {@code SUPERVISA_CDC_*} que ya existian.</li>
 *   <li>Perfil B: las variables {@code SUPERVISA_B_DB_*} y {@code SUPERVISA_B_CDC_*}.</li>
 * </ul>
 *
 * La eleccion se guarda en {@link #getArchivo()} para que sobreviva a un reinicio del contenedor:
 * el archivo vive en el volumen {@code /app/data}, junto a los offsets del CDC. Se lee de forma
 * perezosa en el primer acceso, ya que el valor solo puede consultarse cuando la vinculacion de
 * propiedades termino.
 */
@ConfigurationProperties(prefix = "supervisa.basedatos")
public class BaseDatosPerfiles {

    private static final Logger log = LoggerFactory.getLogger(BaseDatosPerfiles.class);

    public static final String PERFIL_A = "A";
    public static final String PERFIL_B = "B";

    private static final String OFFSETS_A = "/app/data/cdc-offsets.dat";

    /** Archivo donde queda escrita la seleccion. */
    private String archivo = "/app/data/base-activa.txt";

    /** Perfil que manda si el archivo todavia no existe. */
    private String activaInicial = PERFIL_A;

    /** Se enlazan por el getter, como los objetos anidados de Spring Boot: no hay setter. */
    private final Perfil a = new Perfil();
    private final Perfil b = new Perfil();

    private final AtomicReference<String> activa = new AtomicReference<>(PERFIL_A);
    private final AtomicLong generacion = new AtomicLong();
    private volatile boolean archivoLeido;

    /**
     * La conexion a la base que el CDC debe escuchar, ya resuelta: host, puerto, usuario,
     * clave, base y archivo de offsets propio (cada base tiene su LSN, asi que no se comparte).
     */
    public record Conexion(String host, String puerto, String usuario, String password,
                           String base, String offsets) {}

    /** Una de las dos bases configuradas en el entorno. */
    public static class Perfil {

        private String jdbcUrl = "";
        private String jdbcUser = "";
        private String jdbcPassword = "";
        private int jdbcPool = 10;

        private String cdcHost = "";
        private String cdcPort = "5432";
        private String cdcUser = "";
        private String cdcPassword = "";
        private String cdcDb = "";
        private String cdcOffsets = "";

        public String getJdbcUrl() {
            return jdbcUrl;
        }

        public void setJdbcUrl(String jdbcUrl) {
            this.jdbcUrl = vacio(jdbcUrl);
        }

        public String getJdbcUser() {
            return jdbcUser;
        }

        public void setJdbcUser(String jdbcUser) {
            this.jdbcUser = vacio(jdbcUser);
        }

        public String getJdbcPassword() {
            return jdbcPassword;
        }

        public void setJdbcPassword(String jdbcPassword) {
            this.jdbcPassword = vacio(jdbcPassword);
        }

        public int getJdbcPool() {
            return jdbcPool;
        }

        public void setJdbcPool(int jdbcPool) {
            this.jdbcPool = jdbcPool;
        }

        public String getCdcHost() {
            return cdcHost;
        }

        public void setCdcHost(String cdcHost) {
            this.cdcHost = vacio(cdcHost);
        }

        public String getCdcPort() {
            return cdcPort;
        }

        public void setCdcPort(String cdcPort) {
            this.cdcPort = vacio(cdcPort);
        }

        public String getCdcUser() {
            return cdcUser;
        }

        public void setCdcUser(String cdcUser) {
            this.cdcUser = vacio(cdcUser);
        }

        public String getCdcPassword() {
            return cdcPassword;
        }

        public void setCdcPassword(String cdcPassword) {
            this.cdcPassword = vacio(cdcPassword);
        }

        public String getCdcDb() {
            return cdcDb;
        }

        public void setCdcDb(String cdcDb) {
            this.cdcDb = vacio(cdcDb);
        }

        public String getCdcOffsets() {
            return cdcOffsets;
        }

        public void setCdcOffsets(String cdcOffsets) {
            this.cdcOffsets = vacio(cdcOffsets);
        }

        /**
         * Sin URL JDBC no hay a donde apuntar el backend, y sin clave el servidor la rechaza:
         * el perfil no sirve y el switch no debe poder moverse hasta dejarlo completo.
         */
        public boolean jdbcConfigurado() {
            return noVacio(jdbcUrl) && noVacio(jdbcPassword);
        }

        /** Igual que {@link #jdbcConfigurado()}: Debezium necesita host y clave para abrir su conexion. */
        public boolean cdcConfigurado() {
            return noVacio(cdcHost) && noVacio(cdcPassword);
        }

        private static boolean noVacio(String valor) {
            return valor != null && !valor.isBlank();
        }

        private static String vacio(String valor) {
            return valor == null ? "" : valor.trim();
        }
    }

    public String getArchivo() {
        return archivo;
    }

    public void setArchivo(String archivo) {
        this.archivo = archivo;
    }

    public String getActivaInicial() {
        return activaInicial;
    }

    public void setActivaInicial(String activaInicial) {
        this.activaInicial = activaInicial;
    }

    public Perfil getA() {
        return a;
    }

    public Perfil getB() {
        return b;
    }

    /** Identificador del perfil que manda ahora: {@link #PERFIL_A} o {@link #PERFIL_B}. */
    public String activa() {
        asegurarArchivoLeido();
        return activa.get();
    }

    /**
     * Se incrementa cada vez que cambia la base activa. El CDC la observa para saber que el
     * motor que esta corriendo quedo contra un destino viejo y tiene que reconstruirse.
     */
    public long generacion() {
        return generacion.get();
    }

    public Perfil perfil(String id) {
        return PERFIL_B.equals(normalizar(id)) ? b : a;
    }

    public Perfil activo() {
        return perfil(activa());
    }

    /** La conexion del perfil que manda, lista para que Debezium la use. */
    public Conexion conexionActiva() {
        return conexion(activa());
    }

    public Conexion conexion(String id) {
        String perfilId = normalizar(id);
        Perfil p = perfil(perfilId);
        String offsets = p.getCdcOffsets();
        if (offsets == null || offsets.isBlank()) {
            offsets = PERFIL_A.equals(perfilId) ? OFFSETS_A : "/app/data/cdc-offsets-" + perfilId.toLowerCase() + ".dat";
        }
        return new Conexion(p.getCdcHost(), p.getCdcPort(), p.getCdcUser(), p.getCdcPassword(),
                p.getCdcDb(), offsets);
    }

    /**
     * Cambia el destino del backend y del CDC.
     *
     * @return {@code true} si la seleccion cambio; {@code false} si ya se apuntaba ahi.
     * @throws IllegalArgumentException si el identificador no es A o B, o si el destino no esta
     *                                  configurado en el entorno.
     */
    public synchronized boolean cambiar(String id) {
        String destino = normalizar(id);
        asegurarArchivoLeido();

        Perfil perfilDestino = perfil(destino);
        if (!perfilDestino.jdbcConfigurado()) {
            throw new IllegalArgumentException("El perfil " + destino
                    + " no tiene URL JDBC o clave JDBC configuradas en el entorno");
        }
        if (!perfilDestino.cdcConfigurado()) {
            throw new IllegalArgumentException("El perfil " + destino
                    + " no tiene host de CDC o clave de CDC configuradas en el entorno");
        }

        String anterior = activa.get();
        if (destino.equals(anterior)) {
            return false;
        }
        guardar(destino);
        activa.set(destino);
        generacion.incrementAndGet();
        log.info("Base de datos activa: {} -> {}", anterior, destino);
        return true;
    }

    /** Normaliza el identificador; cualquier cosa que no sea A o B es un error del llamador. */
    public static String normalizar(String id) {
        if (id == null) {
            throw new IllegalArgumentException("Se requiere el identificador del perfil (A o B)");
        }
        String limpio = id.trim().toUpperCase();
        if (PERFIL_A.equals(limpio)) {
            return PERFIL_A;
        }
        if (PERFIL_B.equals(limpio)) {
            return PERFIL_B;
        }
        throw new IllegalArgumentException("Perfil desconocido: " + id + " (se espera A o B)");
    }

    /**
     * La primera consulta decide el perfil: manda el archivo si existe, y si no el valor inicial.
     * Se hace perezoso porque el archivo solo es legible cuando la vinculacion de propiedades
     * termino, y el CDC puede pedir el valor muy temprano.
     */
    private void asegurarArchivoLeido() {
        if (archivoLeido) {
            return;
        }
        synchronized (this) {
            if (archivoLeido) {
                return;
            }
            String guardado = leer();
            if (PERFIL_A.equals(guardado) || PERFIL_B.equals(guardado)) {
                activa.set(guardado);
            } else {
                activa.set(normalizarSeguro(activaInicial));
            }
            archivoLeido = true;
        }
    }

    private static String normalizarSeguro(String id) {
        try {
            return normalizar(id);
        } catch (IllegalArgumentException e) {
            return PERFIL_A;
        }
    }

    private String leer() {
        Path ruta = ruta();
        if (ruta == null || !Files.isRegularFile(ruta)) {
            return null;
        }
        try {
            return Files.readString(ruta, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            log.warn("No se pudo leer {} ({}): se usara el perfil inicial", ruta, e.getMessage());
            return null;
        }
    }

    /**
     * Escribe la seleccion. Si el volumen no admite escritura el cambio igual queda en memoria,
     * pero se avisa: sin el archivo la eleccion no sobrevive al reinicio.
     */
    private void guardar(String destino) {
        Path ruta = ruta();
        if (ruta == null) {
            log.warn("No hay ruta de guardado: la base {} no sobrevivira a un reinicio", destino);
            return;
        }
        try {
            Path padre = ruta.getParent();
            if (padre != null) {
                Files.createDirectories(padre);
            }
            Files.writeString(ruta, destino + System.lineSeparator(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("No se pudo guardar la base activa en {} ({}): el cambio solo vale hasta el reinicio",
                    ruta, e.getMessage());
        }
    }

    private Path ruta() {
        if (archivo == null || archivo.isBlank()) {
            return null;
        }
        try {
            return Paths.get(archivo);
        } catch (RuntimeException e) {
            log.warn("Ruta de guardado invalida: {}", archivo);
            return null;
        }
    }
}
