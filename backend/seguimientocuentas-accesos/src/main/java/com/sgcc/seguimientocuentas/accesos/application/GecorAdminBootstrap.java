package com.sgcc.seguimientocuentas.accesos.application;

import com.sgcc.seguimientocuentas.accesos.adapter.out.jpa.GecorRepositorio;
import com.sgcc.seguimientocuentas.accesos.config.GecorProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Aplica la lista de administradores configurados también a usuarios ya existentes en GECOR. */
@Component
public class GecorAdminBootstrap {

    private static final Logger log = LoggerFactory.getLogger(GecorAdminBootstrap.class);

    private final GecorRepositorio repositorio;
    private final GecorProperties properties;

    public GecorAdminBootstrap(GecorRepositorio repositorio, GecorProperties properties) {
        this.repositorio = repositorio;
        this.properties = properties;
    }

    /** La aplicación llega a READY después de que GecorMigraciones haya aplicado Flyway. */
    @EventListener(ApplicationReadyEvent.class)
    public void promoverAdministradoresConfigurados() {
        if (!properties.configurada()) {
            return;
        }
        try {
            int promovidos = repositorio.promoverAdministradoresConfigurados(
                    properties.getAdminCorreos(), properties.getAdminNombres());
            log.info("GECOR: {} usuario(s) existente(s) promovido(s) por la lista de administradores configurada",
                    promovidos);
        } catch (Exception e) {
            log.error("No se pudo aplicar la lista de administradores configurada en GECOR: {}",
                    e.getMessage(), e);
        }
    }
}
