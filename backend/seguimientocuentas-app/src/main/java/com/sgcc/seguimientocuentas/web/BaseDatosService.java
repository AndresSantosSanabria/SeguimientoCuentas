package com.sgcc.seguimientocuentas.web;

import com.sgcc.seguimientocuentas.cdc.adapter.in.CDCListener;
import com.sgcc.seguimientocuentas.accesos.application.SesionService;
import com.sgcc.seguimientocuentas.common.basedatos.BaseDatosPerfiles;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.SupervisorJdbcRepository;
import com.sgcc.seguimientocuentas.contratos.application.ContratoResumenIndex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * El switch de base de datos de la pantalla de Configuracion.
 *
 * Mover el switch hace tres cosas en el mismo orden: guarda la eleccion para que sobreviva al
 * reinicio, cierra el motor CDC para que deje de traer eventos de la base anterior y vuelve a
 * cargar el indice desde la base recien elegida. Sin esa recarga el resumen seguiria mostrando
 * los contratos del origen anterior, porque pgoutput arranca sin snapshot.
 *
 * Requiere USUARIOS_ADMINISTRAR, igual que el resto de la pantalla: lo exige el controller.
 */
@Service
public class BaseDatosService {

    private static final Logger log = LoggerFactory.getLogger(BaseDatosService.class);

    private final BaseDatosPerfiles perfiles;
    private final ContratoResumenIndex indice;
    private final SupervisorJdbcRepository supervisorRepository;
    private final SesionService sesionService;
    private final ObjectProvider<CDCListener> cdcListener;
    private final boolean cdcHabilitado;

    public BaseDatosService(BaseDatosPerfiles perfiles,
                            ContratoResumenIndex indice,
                            SupervisorJdbcRepository supervisorRepository,
                            SesionService sesionService,
                            ObjectProvider<CDCListener> cdcListener,
                            @Value("${cdc.enabled:true}") boolean cdcHabilitado) {
        this.perfiles = perfiles;
        this.indice = indice;
        this.supervisorRepository = supervisorRepository;
        this.sesionService = sesionService;
        this.cdcListener = cdcListener;
        this.cdcHabilitado = cdcHabilitado;
    }

    /** Lo que se muestra en la pestaña: sin claves, solo a donde apunta cada perfil. */
    public record EstadoBaseDatos(String activa, boolean cdcHabilitado, List<PerfilEstado> perfiles) {}

    public record PerfilEstado(String id, String nombre, String jdbcUrl, String jdbcUser, int jdbcPool,
                               String cdcHost, String cdcPort, String cdcUser, String cdcDb,
                               boolean configurado, boolean cdcConfigurado) {}

    public EstadoBaseDatos estado() {
        return new EstadoBaseDatos(perfiles.activa(), cdcHabilitado,
                List.of(describir(BaseDatosPerfiles.PERFIL_A, "Perfil A"),
                        describir(BaseDatosPerfiles.PERFIL_B, "Perfil B")));
    }

    private PerfilEstado describir(String id, String nombre) {
        BaseDatosPerfiles.Perfil perfil = perfiles.perfil(id);
        if (BaseDatosPerfiles.PERFIL_B.equals(id) && !perfil.getCdcDb().isBlank()) {
            nombre += " (" + perfil.getCdcDb() + ")";
        }
        return new PerfilEstado(id, nombre,
                perfil.getJdbcUrl(), perfil.getJdbcUser(), perfil.getJdbcPool(),
                perfil.getCdcHost(), perfil.getCdcPort(), perfil.getCdcUser(), perfil.getCdcDb(),
                perfil.jdbcConfigurado(), perfil.cdcConfigurado());
    }

    /**
     * Apunta backend y CDC al perfil pedido. Si el CDC esta apagado el cambio igual se aplica al
     * JDBC: solo se omite la reconexion del motor.
     */
    public synchronized void cambiar(String perfilId) {
        CDCListener listener = cdcListener.getIfAvailable();
        if (listener != null) {
            synchronized (listener) {
                cambiarPerfil(perfilId, listener);
            }
        } else {
            cambiarPerfil(perfilId, null);
        }
    }

    private void cambiarPerfil(String perfilId, CDCListener listener) {
        if (!perfiles.cambiar(perfilId)) {
            log.info("Base de datos ya apuntaba al perfil {}", BaseDatosPerfiles.normalizar(perfilId));
            return;
        }
        if (listener != null) {
            // Primero se corta el flujo viejo: si no, un evento de la base anterior podria llegar
            // despues de la recarga y dejar una ficha que ya no corresponde.
            listener.reconectar();
        } else if (cdcHabilitado) {
            log.warn("CDC habilitado pero sin listener: el cambio solo alcanza al JDBC");
        }
        sesionService.invalidarTodos();
        recargarIndice();
    }

    /** El resumen se reconstruye desde la base activa; es la unica fuente de verdad del frontend. */
    private void recargarIndice() {
        try {
            supervisorRepository.invalidarCaches();
            indice.cargar();
            log.info("Indice recargado contra el perfil {}", perfiles.activa());
        } catch (Exception e) {
            log.error("No se pudo recargar el indice tras el cambio de base: {}", e.getMessage(), e);
            throw new IllegalStateException("No se pudieron recalcular los datos desde el perfil "
                    + perfiles.activa(), e);
        }
    }
}
