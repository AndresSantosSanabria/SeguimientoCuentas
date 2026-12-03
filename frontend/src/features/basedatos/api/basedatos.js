import { getJson, putJson } from '@/shared/services';

/** Los dos perfiles de base de datos, cual esta activo y si el CDC esta encendido. */
export function fetchBaseDatos() {
    return getJson('/api/configuracion/base-datos');
}

/**
 * Apunta backend y CDC al perfil indicado ('A' o 'B').
 * El backend guarda la eleccion, recarga el indice y reconecta el motor CDC.
 */
export function cambiarBaseDatos(perfil) {
    return putJson('/api/configuracion/base-datos', { perfil });
}
