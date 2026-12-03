package com.sgcc.seguimientocuentas.common.basedatos;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registra {@link BaseDatosPerfiles} como bean de propiedades, igual que GecorConfig con GECOR. */
@Configuration
@EnableConfigurationProperties(BaseDatosPerfiles.class)
public class BaseDatosConfig {
}
