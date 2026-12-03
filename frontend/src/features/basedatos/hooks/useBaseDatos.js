import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { cambiarBaseDatos, fetchBaseDatos } from '@/features/basedatos/api/basedatos';
import { queryKeys } from '@/shared/services';

const COMUN = {
    staleTime: 0,
    refetchOnWindowFocus: false,
};

export function useBaseDatos() {
    return useQuery({
        queryKey: queryKeys.configuracion.baseDatos,
        queryFn: fetchBaseDatos,
        ...COMUN,
    });
}

/**
 * Al cambiar de base el backend recarga el resumen desde el destino nuevo, asi que la lista
 * de contratos que estaba cacheada ya no describe la base que se esta viendo: se invalida.
 */
export function useCambiarBaseDatos() {
    const queryClient = useQueryClient();
    return useMutation({
        mutationFn: (perfil) => cambiarBaseDatos(perfil),
        onSettled: async () => {
            // Refresca tambien si el servidor informa un fallo: puede haber cambiado de perfil
            // antes de fallar al recalcular y el cliente debe mostrar el estado real.
            await Promise.all([
                queryClient.invalidateQueries({ queryKey: queryKeys.configuracion.baseDatos }),
                queryClient.invalidateQueries({ queryKey: queryKeys.contratos, refetchType: 'active' }),
                queryClient.invalidateQueries({ queryKey: queryKeys.analitica, refetchType: 'active' }),
            ]);
        },
    });
}
