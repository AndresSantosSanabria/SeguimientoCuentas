package com.sgcc.seguimientocuentas.config;

import com.sgcc.seguimientocuentas.common.basedatos.BaseDatosPerfiles;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.AbstractDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;

/** Un solo cupo fisico para todas las consultas a SUPERVISA, incluso al cambiar de perfil. */
@Configuration
public class BaseDatosDataSourceConfig {

    @Bean(destroyMethod = "close")
    public PerfilActivoDataSource dataSource(BaseDatosPerfiles perfiles) {
        return new PerfilActivoDataSource(perfiles);
    }

    static final class PerfilActivoDataSource extends AbstractDataSource implements AutoCloseable {
        private final BaseDatosPerfiles perfiles;
        private final HikariDataSource pool;
        private final ConexionFisica origen;

        PerfilActivoDataSource(BaseDatosPerfiles perfiles) {
            this.perfiles = perfiles;
            origen = new ConexionFisica(perfiles);
            HikariConfig config = new HikariConfig();
            config.setDataSource(origen);
            config.setPoolName("supervisa");
            config.setMaximumPoolSize(1);
            config.setMinimumIdle(0);
            config.setIdleTimeout(30_000);
            config.setConnectionTimeout(10_000);
            config.setInitializationFailTimeout(-1);
            pool = new HikariDataSource(config);
        }

        @Override
        public Connection getConnection() throws SQLException {
            while (true) {
                Connection prestada = pool.getConnection();
                if (origen.perfil == perfiles.activo()) {
                    return prestada;
                }
                // La consulta anterior ya devolvio la conexion. Descartarla antes de cambiar.
                pool.evictConnection(prestada);
            }
        }

        @Override
        public Connection getConnection(String user, String password) throws SQLException {
            throw new SQLFeatureNotSupportedException("Las credenciales dependen del perfil activo");
        }

        @Override
        public void close() {
            pool.close();
        }
    }

    private static final class ConexionFisica extends AbstractDataSource {
        private final BaseDatosPerfiles perfiles;
        private volatile BaseDatosPerfiles.Perfil perfil;
        private Connection anterior;

        ConexionFisica(BaseDatosPerfiles perfiles) {
            this.perfiles = perfiles;
        }

        @Override
        public synchronized Connection getConnection() throws SQLException {
            // Hikari puede cerrar de forma asincrona una conexion retirada.
            if (anterior != null && !anterior.isClosed()) {
                anterior.close();
            }
            perfil = perfiles.activo();
            anterior = DriverManager.getConnection(perfil.getJdbcUrl(), perfil.getJdbcUser(), perfil.getJdbcPassword());
            return anterior;
        }

        @Override
        public Connection getConnection(String user, String password) throws SQLException {
            throw new SQLFeatureNotSupportedException();
        }
    }
}
