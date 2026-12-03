package com.sgcc.seguimientocuentas.config;

import com.sgcc.seguimientocuentas.common.basedatos.BaseDatosPerfiles;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * El origen de datos del backend, conmutable entre los dos perfiles de {@link BaseDatosPerfiles}.
 *
 * Spring Boot solo arma un DataSource si nadie mas lo define, asi que este bean reemplaza al suyo:
 * en vez de una direccion fija hay dos pools, y en cada conexion se pregunta cual esta activa.
 * Los pools se crean perezosos (Hikari no falla al arrancar si una base esta caida) y se
 * descartan solos cuando nadie los usa, que es lo que permite convivir con el limite de
 * conexiones del servidor alternativo.
 *
 * El pool de GECOR no pasa por aqui: vive a parte en {@code GecorDatabase}, como hasta ahora.
 */
@Configuration
public class BaseDatosDataSourceConfig {

    private static final Logger log = LoggerFactory.getLogger(BaseDatosDataSourceConfig.class);

    @Bean
    public DataSource dataSource(BaseDatosPerfiles perfiles) {
        Map<Object, Object> destinos = new LinkedHashMap<>();
        destinos.put(BaseDatosPerfiles.PERFIL_A, pool(perfiles.getA(), "supervisa-a"));
        if (perfiles.getB().jdbcConfigurado()) {
            destinos.put(BaseDatosPerfiles.PERFIL_B, pool(perfiles.getB(), "supervisa-b"));
        } else {
            log.warn("Perfil B incompleto (SUPERVISA_B_DB_URL o SUPERVISA_B_DB_PASSWORD): el switch solo podra volver a A");
        }

        PerfilActivoDataSource enrutador = new PerfilActivoDataSource(perfiles);
        enrutador.setTargetDataSources(destinos);
        enrutador.setDefaultTargetDataSource(destinos.get(BaseDatosPerfiles.PERFIL_A));
        enrutador.setLenientFallback(true);
        log.info("Origen de datos supervisa listo con {} perfil(s)", destinos.size());
        return enrutador;
    }

    /**
     * Pool de un perfil. El alterno suele venir con cupo de conexiones, asi que no mantiene
     * conexiones ociosas: se llenan cuando se necesitan y se sueltan a los 30 segundos.
     */
    private static DataSource pool(BaseDatosPerfiles.Perfil perfil, String nombre) {
        HikariConfig config = new HikariConfig();
        config.setPoolName(nombre);
        config.setJdbcUrl(perfil.getJdbcUrl());
        config.setUsername(perfil.getJdbcUser());
        config.setPassword(perfil.getJdbcPassword());
        config.setMaximumPoolSize(Math.max(1, perfil.getJdbcPool()));
        config.setMinimumIdle(0);
        config.setIdleTimeout(30_000);
        config.setConnectionTimeout(10_000);
        // No explota al arrancar si la base esta inalcanzable: el error aparece en la primera consulta.
        config.setInitializationFailTimeout(-1);
        return new HikariDataSource(config);
    }

    /** Mira la seleccion vigente en cada conexion, de modo que un cambio se nota sin reiniciar. */
    static class PerfilActivoDataSource extends AbstractRoutingDataSource {

        private final BaseDatosPerfiles perfiles;

        PerfilActivoDataSource(BaseDatosPerfiles perfiles) {
            this.perfiles = perfiles;
        }

        @Override
        protected Object determineCurrentLookupKey() {
            return perfiles.activa();
        }
    }
}
