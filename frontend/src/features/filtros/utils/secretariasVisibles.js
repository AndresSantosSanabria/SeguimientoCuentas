import { secretariasDisponibles } from '@/features/cuentas';
import { normalizar } from '@/shared/utils';

/** Secretarías presentes en los datos permitidos por el backend y asignadas a la sesión. */
export function secretariasVisibles(contratos, { secretarias = [], verTodasSecretarias = false } = {}) {
  const disponibles = secretariasDisponibles(contratos ?? []);
  const permitidas = verTodasSecretarias
    ? null
    : new Set((secretarias ?? []).map(normalizar).filter(Boolean));
  const unicas = new Map();

  for (const nombre of disponibles) {
    const clave = normalizar(nombre);
    if (!clave || (permitidas && !permitidas.has(clave)) || unicas.has(clave)) continue;
    unicas.set(clave, nombre);
  }

  return [...unicas.values()];
}
