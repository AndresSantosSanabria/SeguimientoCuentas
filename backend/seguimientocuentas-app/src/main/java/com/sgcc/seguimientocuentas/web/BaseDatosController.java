package com.sgcc.seguimientocuentas.web;

import com.sgcc.seguimientocuentas.accesos.application.AccesosService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.function.Supplier;

/**
 * El switch de base de datos de la pantalla de Configuracion.
 *
 * Leer y escribir exige USUARIOS_ADMINISTRAR, igual que usuarios, roles y permisos: mover el
 * destino del CDC es tan sensible como conceder un permiso.
 */
@RestController
@RequestMapping("/api/configuracion/base-datos")
public class BaseDatosController {

    private final BaseDatosService service;
    private final AccesosService accesos;

    public BaseDatosController(BaseDatosService service, AccesosService accesos) {
        this.service = service;
        this.accesos = accesos;
    }

    public record CambioRequest(String perfil) {}

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public BaseDatosService.EstadoBaseDatos estado() {
        return conGuardia(service::estado);
    }

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cambiar(@RequestBody(required = false) CambioRequest peticion) {
        conGuardia(() -> {
            if (peticion == null || peticion.perfil() == null || peticion.perfil().isBlank()) {
                throw new IllegalArgumentException("Se requiere el perfil destino (A o B)");
            }
            service.cambiar(peticion.perfil());
            return null;
        });
    }

    /** Traduce la falta de permiso a 403 y las validaciones a 400. */
    private <T> T conGuardia(Supplier<T> accion) {
        try {
            accesos.exigirAdministrador();
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, e.getMessage(), e);
        }
        try {
            return accion.get();
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }
}
