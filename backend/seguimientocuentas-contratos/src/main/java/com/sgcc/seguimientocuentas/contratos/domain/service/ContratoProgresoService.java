package com.sgcc.seguimientocuentas.contratos.domain.service;

import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.CtPEstadoRepository;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.CtTContratoSapRepository;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.CtTRazabilidadRepository;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.ContratoResumenProyeccion;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.InformeActividadJdbcRepository;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.InformeActividadRow;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.SupervisionJdbcRepository;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.SupervisionJdbcRepository.UltimaSupervision;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.SupervisorJdbcRepository;
import com.sgcc.seguimientocuentas.contratos.adapter.out.jpa.UsuarioAutoJdbcRepository;
import com.sgcc.seguimientocuentas.contratos.domain.model.Catalogos;
import com.sgcc.seguimientocuentas.contratos.domain.model.CtPEstado;
import com.sgcc.seguimientocuentas.contratos.domain.model.CtTContratoSap;
import com.sgcc.seguimientocuentas.contratos.domain.model.CtTRazabilidad;
import com.sgcc.seguimientocuentas.contratos.domain.model.FichaContrato;
import com.sgcc.seguimientocuentas.contratos.domain.model.UsuarioAuto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lee la base y la traduce a fichas en memoria. Es el unico sitio que toca SQL para el resumen:
 * se llama al arrancar, cuando el CDC menciona un contrato que no esta en memoria, y cuando el
 * motor pgoutput se reconecta. El resto del tiempo el CDC parcha las fichas sin consultar nada.
 */
@Service
public class ContratoProgresoService {

    private static final Logger log = LoggerFactory.getLogger(ContratoProgresoService.class);

    private static final Map<Integer, String> SIGUIENTES_PASOS = Map.ofEntries(
            Map.entry(1, "Enviar informe de actividades a revisión"),
            Map.entry(2, "Supervisor revisa y aprueba o rechaza"),
            Map.entry(3, "Contratista corrige y reenvía el informe"),
            Map.entry(4, "Firmar informe de actividades"),
            Map.entry(5, "Solicitar pantallas SECOP y firmar"),
            Map.entry(6, "Cargar pantallas SECOP"),
            Map.entry(7, "Supervisor aprueba o rechaza SECOP"),
            Map.entry(8, "Corregir pantallas SECOP"),
            Map.entry(9, "Registrar supervisión"),
            Map.entry(10, "Contratista corrige y reenvía el informe"),
            Map.entry(11, "Crear RAS"),
            Map.entry(12, "Enviar informe al enlace"),
            Map.entry(13, "Enviar informe al área jurídica"),
            Map.entry(14, "Enviar informe al usuario MM"),
            Map.entry(15, "Enviar informe al usuario FI"),
            Map.entry(16, "Enviar informe al ordenador del gasto"),
            Map.entry(17, "Enviar informe a tesorería"),
            Map.entry(18, "Aprobación final por tesorería"),
            Map.entry(19, "Proceso completado")
    );

    private final CtTContratoSapRepository contratoSapRepository;
    private final SupervisionJdbcRepository supervisionJdbcRepository;
    private final CtTRazabilidadRepository trazabilidadRepository;
    private final CtPEstadoRepository estadoRepository;
    private final InformeActividadJdbcRepository informeActividadRepository;
    private final SupervisorJdbcRepository supervisorRepository;
    private final UsuarioAutoJdbcRepository usuarioAutoRepository;

    private final Map<Integer, String> estadosMap = new ConcurrentHashMap<>();
    private final Map<Long, String> nombresSupervisor = new ConcurrentHashMap<>();
    private final Map<Long, UsuarioAuto> usuariosAuto = new ConcurrentHashMap<>();

    public ContratoProgresoService(CtTContratoSapRepository contratoSapRepository,
                                    SupervisionJdbcRepository supervisionJdbcRepository,
                                    CtTRazabilidadRepository trazabilidadRepository,
                                    CtPEstadoRepository estadoRepository,
                                    InformeActividadJdbcRepository informeActividadRepository,
                                    SupervisorJdbcRepository supervisorRepository,
                                    UsuarioAutoJdbcRepository usuarioAutoRepository) {
        this.contratoSapRepository = contratoSapRepository;
        this.supervisionJdbcRepository = supervisionJdbcRepository;
        this.trazabilidadRepository = trazabilidadRepository;
        this.estadoRepository = estadoRepository;
        this.informeActividadRepository = informeActividadRepository;
        this.supervisorRepository = supervisorRepository;
        this.usuarioAutoRepository = usuarioAutoRepository;
    }

    public synchronized Catalogos catalogos() {
        return new Catalogos(Map.copyOf(estadosMap), SIGUIENTES_PASOS,
                Map.copyOf(nombresSupervisor), Map.copyOf(usuariosAuto));
    }

    /** Recarga de forma estricta los catalogos al cambiar entre perfiles de base de datos. */
    public synchronized void recargarCatalogosDesdeBaseActiva() {
        Map<Integer, String> estadosNuevos = new LinkedHashMap<>();
        for (CtPEstado estado : estadoRepository.findAll()) {
            if (estado.getId() != null && estado.getDescripcion() != null) {
                estadosNuevos.put(estado.getId(), estado.getDescripcion());
            }
        }
        Map<Long, String> supervisoresNuevos = supervisorRepository.nombresPorId();
        Map<Long, UsuarioAuto> usuariosNuevos = usuarioAutoRepository.porIdAuto();

        estadosMap.clear();
        estadosMap.putAll(estadosNuevos);
        nombresSupervisor.clear();
        nombresSupervisor.putAll(supervisoresNuevos);
        usuariosAuto.clear();
        usuariosAuto.putAll(usuariosNuevos);
        log.info("Catalogos recargados para el perfil activo: {} estados, {} supervisores y {} usuarios de trazabilidad",
                estadosMap.size(), nombresSupervisor.size(), usuariosAuto.size());
    }

    /** Texto de los estados: cambia rara vez, y el CDC de ct_p_estado avisa cuando cambia. */
    public void recargarEstados() {
        try {
            Map<Integer, String> leidos = new LinkedHashMap<>();
            for (CtPEstado estado : estadoRepository.findAll()) {
                if (estado.getId() != null && estado.getDescripcion() != null) {
                    leidos.put(estado.getId(), estado.getDescripcion());
                }
            }
            if (!leidos.isEmpty()) {
                estadosMap.clear();
                estadosMap.putAll(leidos);
            }
        } catch (Exception e) {
            log.warn("No se pudo leer ct_p_estado: {}", e.getMessage());
        }
    }

    public void recargarSupervisores() {
        try {
            nombresSupervisor.clear();
            nombresSupervisor.putAll(supervisorRepository.nombresPorId());
        } catch (Exception e) {
            log.warn("No se pudo leer t_usuarios: {}", e.getMessage());
        }
    }

    /** Las personas de la trazabilidad con su rol: quién se movió y con qué papel. */
    public void recargarUsuariosAuto() {
        try {
            Map<Long, UsuarioAuto> leidos = usuarioAutoRepository.porIdAuto();
            if (!leidos.isEmpty()) {
                usuariosAuto.clear();
                usuariosAuto.putAll(leidos);
            }
        } catch (Exception e) {
            log.warn("No se pudo leer ct_t_user_auto: {}", e.getMessage());
        }
    }

    public void actualizarSupervisor(long id, String nombre, boolean borrar) {
        if (id <= 0) return;
        if (borrar || nombre == null || nombre.isBlank()) nombresSupervisor.remove(id);
        else nombresSupervisor.put(id, nombre.trim());
    }

    /**
     * Reconstruye todas las fichas desde la base. Es la unica consulta pesada del sistema y ocurre
     * dos veces en la vida del proceso: al arrancar y cuando el motor CDC vuelve a conectarse.
     */
    public List<FichaContrato> cargarFichas() {
        long inicio = System.currentTimeMillis();
        Map<String, FichaContrato> fichas = new LinkedHashMap<>();
        for (ContratoResumenProyeccion contrato : contratoSapRepository.findContratosResumen()) {
            fichas.put(contrato.getNoContrato(), ficha(contrato));
        }

        for (CtTRazabilidad traza : trazabilidadRepository.findUltimaDeTodos()) {
            anadirTraza(fichas, traza);
        }
        for (CtTRazabilidad traza : trazabilidadRepository.findPorInformeDeTodos()) {
            anadirTraza(fichas, traza);
        }
        for (InformeActividadRow informe : informeActividadRepository.listarTodos()) {
            FichaContrato ficha = fichas.get(informe.noContrato());
            if (ficha != null) {
                ficha.ponerInforme(informe);
            }
        }
        supervisionJdbcRepository.ultimaDeTodos().forEach((noContrato, supervision) -> {
            FichaContrato ficha = fichas.get(noContrato);
            if (ficha != null) {
                ficha.setSupervision(supervision.total(), supervision.porcentajeAvance(), supervision.idSupervisor());
            }
        });

        Catalogos catalogos = catalogos();
        LocalDate hoy = LocalDate.now();
        List<FichaContrato> resultado = new ArrayList<>(fichas.size());
        for (FichaContrato ficha : fichas.values()) {
            synchronized (ficha) {
                ficha.recalcular(catalogos, hoy);
            }
            resultado.add(ficha);
        }
        log.info("Fichas cargadas desde la base: {} contratos en {} ms",
                resultado.size(), System.currentTimeMillis() - inicio);
        return resultado;
    }

    /**
     * Ficha de un contrato que el CDC menciona y todavia no esta en memoria (un contrato recién
     * creado, o uno que todavia no existia cuando se lleno el indice). Cuatro consultas chicas.
     */
    public FichaContrato cargarFicha(String noContrato) {
        Optional<CtTContratoSap> contrato = contratoSapRepository.findByNoContrato(noContrato);
        if (contrato.isEmpty() || !apareceEnResumen(contrato.get().getContratista())) {
            return null;
        }

        CtTContratoSap origen = contrato.get();
        FichaContrato ficha = new FichaContrato(origen.getId(), origen.getNoContrato(), origen.getContratista(),
                origen.getDependencia(), origen.getFechaInicio(), origen.getFechaFin());
        ficha.actualizarMaestro(origen.getContratista(), origen.getDependencia(), origen.getFechaInicio(),
                origen.getFechaFin(), origen.getValorTotal());
        for (CtTRazabilidad traza : trazabilidadRepository.findByNoContratoOrderByIdAsc(noContrato)) {
            ficha.ponerTraza(traza);
        }
        for (InformeActividadRow informe : informeActividadRepository.listarPorContrato(noContrato)) {
            ficha.ponerInforme(informe);
        }
        UltimaSupervision supervision = supervisionJdbcRepository
                .ultimaDeContratos(List.of(noContrato))
                .get(noContrato);
        if (supervision != null) {
            ficha.setSupervision(supervision.total(), supervision.porcentajeAvance(), supervision.idSupervisor());
        }
        synchronized (ficha) {
            ficha.recalcular(catalogos(), LocalDate.now());
        }
        return ficha;
    }

    /** Refresca la agregacion de supervision de unos pocos contratos; es la unica que no cabe en memoria. */
    public Map<String, UltimaSupervision> refrescarSupervisiones(Collection<String> noContratos) {
        return supervisionJdbcRepository.ultimaDeContratos(noContratos);
    }

    private static void anadirTraza(Map<String, FichaContrato> fichas, CtTRazabilidad traza) {
        FichaContrato ficha = fichas.get(traza.getNoContrato());
        if (ficha != null) {
            ficha.ponerTraza(traza);
        }
    }

    private static FichaContrato ficha(ContratoResumenProyeccion contrato) {
        FichaContrato ficha = new FichaContrato(contrato.getId(), contrato.getNoContrato(), contrato.getContratista(),
                contrato.getDependencia(), contrato.getFechaInicio(), contrato.getFechaFin());
        ficha.actualizarMaestro(contrato.getContratista(), contrato.getDependencia(), contrato.getFechaInicio(),
                contrato.getFechaFin(), contrato.getValorTotal());
        return ficha;
    }

    /** Mismo filtro que la consulta del resumen: sin contratista no hay contrato que mostrar. */
    public static boolean apareceEnResumen(String contratista) {
        return contratista != null && !contratista.isBlank();
    }

}
