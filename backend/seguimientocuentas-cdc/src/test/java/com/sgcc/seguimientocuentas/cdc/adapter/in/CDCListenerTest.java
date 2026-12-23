package com.sgcc.seguimientocuentas.cdc.adapter.in;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CDCListenerTest {

    /** PostgreSQL acepta solo minusculas, digitos y guion bajo, hasta 63 caracteres. */
    @Test
    void laRanuraTemporalCumpleLasReglasDeNombreDePostgreSQL() {
        for (int i = 0; i < 100; i++) {
            String ranura = CDCListener.ranuraTemporal();
            assertTrue(ranura.matches("[a-z0-9_]{1,63}"), "Nombre invalido: " + ranura);
        }
    }

    /** Cada conexion abre la suya: dos reconexiones simultaneas no pueden chocar. */
    @Test
    void laRanuraTemporalEsUnicaPorConexion() {
        assertNotEquals(CDCListener.ranuraTemporal(), CDCListener.ranuraTemporal());
    }
}
