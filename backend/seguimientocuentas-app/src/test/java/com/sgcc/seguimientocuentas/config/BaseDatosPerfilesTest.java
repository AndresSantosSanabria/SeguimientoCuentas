package com.sgcc.seguimientocuentas.config;

import com.sgcc.seguimientocuentas.common.basedatos.BaseDatosPerfiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * La vinculacion de los dos perfiles y el ciclo de vida de la seleccion.
 *
 * Es lo que sostiene el switch de la pantalla de Configuracion: si los objetos anidados no se
 * enlazaran, el sistema arrancaria apuntando a A por un motivo distinto al esperado y el cambio
 * de base no tendria a donde moverse.
 */
class BaseDatosPerfilesTest {

    @TempDir
    Path carpeta;

    private BaseDatosPerfiles vincular(Map<String, Object> propiedades) {
        MapConfigurationPropertySource fuente = new MapConfigurationPropertySource();
        propiedades.forEach(fuente::put);
        return new Binder(fuente)
                .bind("supervisa.basedatos", Bindable.of(BaseDatosPerfiles.class))
                .get();
    }

    private Map<String, Object> dosPerfiles() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("supervisa.basedatos.a.jdbc-url", "jdbc:postgresql://local:5432/supervisa");
        p.put("supervisa.basedatos.a.jdbc-user", "postgres");
        p.put("supervisa.basedatos.a.jdbc-password", "postgres");
        p.put("supervisa.basedatos.a.cdc-host", "local");
        p.put("supervisa.basedatos.a.cdc-password", "postgres");
        p.put("supervisa.basedatos.a.cdc-db", "supervisa");
        p.put("supervisa.basedatos.b.jdbc-url", "jdbc:postgresql://172.20.6.59:5432/supervisa");
        p.put("supervisa.basedatos.b.jdbc-user", "supervisa_lectura");
        p.put("supervisa.basedatos.b.jdbc-password", "clave-qa");
        p.put("supervisa.basedatos.b.jdbc-pool", 2);
        p.put("supervisa.basedatos.b.cdc-host", "172.20.6.59");
        p.put("supervisa.basedatos.b.cdc-user", "supervisa_lectura");
        p.put("supervisa.basedatos.b.cdc-password", "clave-qa");
        p.put("supervisa.basedatos.b.cdc-db", "supervisa");
        return p;
    }

    @Test
    void enlazaLosDosPerfilesPorSeparado() {
        BaseDatosPerfiles perfiles = vincular(dosPerfiles());

        assertEquals("jdbc:postgresql://local:5432/supervisa", perfiles.getA().getJdbcUrl());
        assertEquals("local", perfiles.getA().getCdcHost());
        assertEquals("supervisa_lectura", perfiles.getB().getJdbcUser());
        assertEquals("172.20.6.59", perfiles.getB().getCdcHost());
        assertEquals(2, perfiles.getB().getJdbcPool());
        assertEquals(10, perfiles.getA().getJdbcPool());
        assertTrue(perfiles.getA().jdbcConfigurado());
        assertTrue(perfiles.getB().cdcConfigurado());
    }

    @Test
    void laConexionDelCdcSaleDelPerfilActivo() {
        BaseDatosPerfiles perfiles = vincular(dosPerfiles());
        perfiles.setArchivo(carpeta.resolve("inexistente.txt").toString());

        BaseDatosPerfiles.Conexion conexion = perfiles.conexionActiva();
        assertEquals("local", conexion.host());
        assertEquals("supervisa", conexion.base());
        // Cada base tiene su LSN: los offsets nunca se comparten entre perfiles.
        assertTrue(conexion.offsets().endsWith("cdc-offsets.dat"));

        perfiles.cambiar("B");
        BaseDatosPerfiles.Conexion alterna = perfiles.conexionActiva();
        assertEquals("172.20.6.59", alterna.host());
        assertEquals("supervisa_lectura", alterna.usuario());
        assertFalse(alterna.offsets().equals(conexion.offsets()));
    }

    @Test
    void elCambioSeGuardaParaSobrevivirAlReinicio() throws Exception {
        Path archivo = carpeta.resolve("base-activa.txt");
        BaseDatosPerfiles perfiles = vincular(dosPerfiles());
        perfiles.setArchivo(archivo.toString());

        assertEquals(BaseDatosPerfiles.PERFIL_A, perfiles.activa());
        assertTrue(perfiles.cambiar("B"));
        assertEquals("B", Files.readString(archivo).trim());

        // Una instancia nueva (el contenedor que reinicia) encuentra la misma eleccion.
        BaseDatosPerfiles reiniciada = vincular(dosPerfiles());
        reiniciada.setArchivo(archivo.toString());
        assertEquals(BaseDatosPerfiles.PERFIL_B, reiniciada.activa());
    }

    @Test
    void elCambioSubeLaGeneracionSoloCuandoRealmenteCambia() {
        BaseDatosPerfiles perfiles = vincular(dosPerfiles());
        perfiles.setArchivo(carpeta.resolve("inexistente.txt").toString());

        assertEquals(0, perfiles.generacion());
        assertFalse(perfiles.cambiar("A"), "apuntar a donde ya se apunta no es un cambio");
        assertEquals(0, perfiles.generacion());

        assertTrue(perfiles.cambiar("B"));
        assertEquals(1, perfiles.generacion());
        assertFalse(perfiles.cambiar("B"));
        assertEquals(1, perfiles.generacion());
    }

    @Test
    void noDejaApuntarAUnPerfilIncompleto() {
        Map<String, Object> incompleto = new LinkedHashMap<>();
        incompleto.put("supervisa.basedatos.a.jdbc-url", "jdbc:postgresql://local:5432/supervisa");
        incompleto.put("supervisa.basedatos.a.cdc-host", "local");
        BaseDatosPerfiles perfiles = vincular(incompleto);
        perfiles.setArchivo(carpeta.resolve("inexistente.txt").toString());

        assertThrows(IllegalArgumentException.class, () -> perfiles.cambiar("B"));
        assertEquals(BaseDatosPerfiles.PERFIL_A, perfiles.activa());
    }

    @Test
    void rechazaIdentificadoresDistintosDeAandB() {
        assertThrows(IllegalArgumentException.class, () -> BaseDatosPerfiles.normalizar("C"));
        assertThrows(IllegalArgumentException.class, () -> BaseDatosPerfiles.normalizar(null));
        assertEquals(BaseDatosPerfiles.PERFIL_A, BaseDatosPerfiles.normalizar(" a "));
    }
}
