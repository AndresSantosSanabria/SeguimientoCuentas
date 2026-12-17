import { Database, KeyRound, ShieldCheck, UserCog, Users } from 'lucide-react';
import { useMemo, useState } from 'react';
import { Badge } from '@/shared/components/ui';
import { Card, CardHeader } from '@/shared/components/ui';
import { EmptyState } from '@/shared/components/ui';
import { ErrorState } from '@/shared/components/ui';
import { PageHeader } from '@/shared/components/ui';
import { TableSkeleton } from '@/shared/components/ui';
import {
    useCambiarRol,
    useDefinirModulo,
    useDefinirPermiso,
    usePermisosAcceso,
    useRolesAcceso,
    useUsuariosAcceso,
} from '@/features/accesos';
import { useBaseDatos, useCambiarBaseDatos } from '@/features/basedatos';
import { formatDateTime } from '@/shared/utils';

const TABS = [
    { id: 'usuarios', label: 'Usuarios', icon: Users },
    { id: 'roles', label: 'Roles', icon: ShieldCheck },
    { id: 'permisos', label: 'Permisos', icon: KeyRound },
    { id: 'base-datos', label: 'Base de datos', icon: Database },
];

const OPCIONES_PERMISO = [
    { valor: 'heredar', etiqueta: 'Heredar del rol' },
    { valor: 'permitir', etiqueta: 'Permitir' },
    { valor: 'denegar', etiqueta: 'Denegar' },
];

function valorTri(estado) {
    if (estado === true) return 'permitir';
    if (estado === false) return 'denegar';
    return 'heredar';
}

function estadoDePermiso(directo, porRol) {
    if (directo === true) return { texto: 'Concedido', tono: 'success' };
    if (directo === false) return { texto: 'Denegado', tono: 'danger' };
    if (porRol) return { texto: 'Por rol', tono: 'info' };
    return { texto: 'Sin permiso', tono: 'neutral' };
}

function agruparPorModulo(permisos) {
    const grupos = new Map();
    for (const permiso of permisos ?? []) {
        const clave = permiso.moduloNombre ?? permiso.modulo ?? 'General';
        if (!grupos.has(clave)) grupos.set(clave, []);
        grupos.get(clave).push(permiso);
    }
    return [...grupos.entries()];
}

function Cargando({ titulo, subtitulo }) {
    return (
        <Card>
            <CardHeader title={titulo} subtitle={subtitulo} />
            <TableSkeleton rows={6} />
        </Card>
    );
}

function Fallo({ onRetry, titulo, mensaje }) {
    return (
        <Card>
            <ErrorState
                title={titulo ?? 'No fue posible cargar la configuración de accesos'}
                message={mensaje ?? 'El backend no respondió con los usuarios, roles y permisos.'}
                onRetry={onRetry}
            />
        </Card>
    );
}

export function ConfiguracionPage() {
    const [tab, setTab] = useState('usuarios');
    const [seleccionado, setSeleccionado] = useState(null);

    return (
        <div className="pila-pagina">
            <PageHeader
                eyebrow="Accesos"
                title="Configuración"
                description="Quién entra, qué rol tiene, qué puede usar y a qué base de datos apunta el sistema. Los permisos granulares se aplican sobre la persona, sin importar su rol."
            />

            <div className="config-tabs" role="tablist" aria-label="Secciones de configuración">
                {TABS.map(({ id, label, icon: Icon }) => (
                    <button
                        key={id}
                        type="button"
                        role="tab"
                        aria-selected={tab === id}
                        className="config-tab"
                        onClick={() => setTab(id)}
                    >
                        <Icon />
                        {label}
                    </button>
                ))}
            </div>

            {tab === 'usuarios' ? (
                <Usuarios seleccionado={seleccionado} onSeleccionar={setSeleccionado} />
            ) : null}
            {tab === 'roles' ? <Roles /> : null}
            {tab === 'permisos' ? <Permisos /> : null}
            {tab === 'base-datos' ? <BaseDatos /> : null}
        </div>
    );
}

function Usuarios({ seleccionado, onSeleccionar }) {
    const { data: usuarios, isLoading, isError, refetch } = useUsuariosAcceso();
    const { data: roles } = useRolesAcceso();
    const { data: permisos } = usePermisosAcceso();
    const cambiarRol = useCambiarRol();

    const usuario = useMemo(
        () => (usuarios ?? []).find((item) => item.keycloakId === seleccionado) ?? null,
        [usuarios, seleccionado],
    );

    if (isLoading) {
        return <Cargando titulo="Usuarios" subtitulo="Cargando usuarios registrados en GECOR." />;
    }
    if (isError) {
        return <Fallo onRetry={() => refetch()} />;
    }
    if (!usuarios || usuarios.length === 0) {
        return (
            <Card>
                <EmptyState
                    icon={UserCog}
                    title="Todavía no hay usuarios registrados"
                    description="Cada persona aparece aquí en su primer ingreso a la plataforma."
                />
            </Card>
        );
    }

    return (
        <>
            <Card>
                <CardHeader
                    title="Usuarios"
                    subtitle="Asigna un rol base y ajusta permisos puntuales por persona."
                    action={<Badge tone="info">{usuarios.length}</Badge>}
                />
                <div className="tabla-envuelta">
                    <table className="tabla-listado">
                        <thead>
                            <tr>
                                <th className="table-th">Usuario</th>
                                <th className="table-th">Rol</th>
                                <th className="table-th table-th-centro">Permisos propios</th>
                                <th className="table-th">Último ingreso</th>
                                <th className="table-th table-th-flecha" aria-label="Abrir" />
                            </tr>
                        </thead>
                        <tbody>
                            {usuarios.map((item) => {
                                const excepciones = Object.keys(item.permisosDirectos ?? {}).length;
                                return (
                                    <tr
                                        key={item.keycloakId}
                                        className="table-row"
                                        onClick={() => onSeleccionar(item.keycloakId)}
                                    >
                                        <td className="table-td celda-titulo">
                                            <span className="config-usuario">
                                                <span className="config-usuario-nombre">{item.nombre}</span>
                                                <span className="config-usuario-correo">{item.correo || 'Sin correo'}</span>
                                            </span>
                                        </td>
                                        <td className="table-td" onClick={(event) => event.stopPropagation()}>
                                            <select
                                                className="input input-corto"
                                                value={item.rolCodigo ?? ''}
                                                disabled={cambiarRol.isPending}
                                                aria-label={`Rol de ${item.nombre}`}
                                                onChange={(event) =>
                                                    cambiarRol.mutate({
                                                        keycloakId: item.keycloakId,
                                                        rolCodigo: event.target.value || null,
                                                    })}
                                            >
                                                <option value="">Sin rol</option>
                                                {(roles ?? []).map((rol) => (
                                                    <option key={rol.codigo} value={rol.codigo}>
                                                        {rol.nombre}
                                                    </option>
                                                ))}
                                            </select>
                                        </td>
                                        <td className="table-td table-td-centro">
                                            {excepciones > 0
                                                ? <Badge tone="warning">{excepciones}</Badge>
                                                : <span className="config-tenue">—</span>}
                                        </td>
                                        <td className="table-td config-tenue">
                                            {item.ultimoIngreso ? formatDateTime(item.ultimoIngreso) : 'Sin ingresos'}
                                        </td>
                                        <td className="table-td table-td-derecha">
                                            <button
                                                type="button"
                                                className="btn btn-ghost"
                                                onClick={(event) => {
                                                    event.stopPropagation();
                                                    onSeleccionar(item.keycloakId);
                                                }}
                                            >
                                                Permisos
                                            </button>
                                        </td>
                                    </tr>
                                );
                            })}
                        </tbody>
                    </table>
                </div>
            </Card>

            {usuario ? (
                <PermisosUsuario
                    usuario={usuario}
                    roles={roles ?? []}
                    permisos={permisos ?? []}
                    onCerrar={() => onSeleccionar(null)}
                />
            ) : null}
        </>
    );
}

function PermisosUsuario({ usuario, roles, permisos, onCerrar }) {
    const definir = useDefinirPermiso();
    const rol = roles.find((item) => item.codigo === usuario.rolCodigo) ?? null;
    const delRol = new Set(rol?.permisos ?? []);
    const grupos = agruparPorModulo(permisos);

    return (
        <Card>
            <CardHeader
                title={`Permisos de ${usuario.nombre}`}
                subtitle={`${rol?.nombre ?? 'Sin rol'} · los cambios se aplican de inmediato`}
                action={(
                    <button type="button" className="btn btn-ghost" onClick={onCerrar}>
                        Cerrar
                    </button>
                )}
            />

            {permisos.length === 0 ? (
                <EmptyState icon={KeyRound} title="Sin permisos en el catálogo" />
            ) : (
                grupos.map(([modulo, lista]) => (
                    <div key={modulo} className="config-grupo">
                        <p className="micro-label micro-label-encabezado">{modulo}</p>
                        <div className="tabla-envuelta">
                            <table className="tabla-interna">
                                <tbody>
                                    {lista.map((permiso) => {
                                        const directo = usuario.permisosDirectos?.[permiso.codigo];
                                        const porRol = delRol.has(permiso.codigo);
                                        const efectivo = directo === undefined ? porRol : directo;
                                        const estado = estadoDePermiso(directo, porRol);
                                        return (
                                            <tr key={permiso.codigo} className="config-permiso-fila">
                                                <td className="table-td">
                                                    <span className="config-usuario">
                                                        <span className="config-usuario-nombre">{permiso.nombre}</span>
                                                        <span className="config-permiso-codigo">{permiso.codigo}</span>
                                                    </span>
                                                </td>
                                                <td className="table-td table-td-centro">
                                                    <Badge tone={estado.tono} dot={efectivo}>
                                                        {estado.texto}
                                                    </Badge>
                                                </td>
                                                <td className="table-td table-td-derecha">
                                                    <select
                                                        className="input input-corto"
                                                        value={valorTri(directo)}
                                                        disabled={definir.isPending}
                                                        aria-label={`Permiso ${permiso.nombre} para ${usuario.nombre}`}
                                                        onChange={(event) => definir.mutate({
                                                            keycloakId: usuario.keycloakId,
                                                            codigo: permiso.codigo,
                                                            permitir: event.target.value === 'permitir'
                                                                ? true
                                                                : event.target.value === 'denegar'
                                                                    ? false
                                                                    : null,
                                                        })}
                                                    >
                                                        {OPCIONES_PERMISO.map((opcion) => (
                                                            <option key={opcion.valor} value={opcion.valor}>
                                                                {opcion.etiqueta}
                                                            </option>
                                                        ))}
                                                    </select>
                                                </td>
                                            </tr>
                                        );
                                    })}
                                </tbody>
                            </table>
                        </div>
                    </div>
                ))
            )}
        </Card>
    );
}

function Roles() {
    const { data: roles, isLoading, isError, refetch } = useRolesAcceso();

    if (isLoading) {
        return <Cargando titulo="Roles" subtitulo="Cargando el catálogo de roles." />;
    }
    if (isError) {
        return <Fallo onRetry={() => refetch()} />;
    }
    if (!roles || roles.length === 0) {
        return (
            <Card>
                <EmptyState icon={ShieldCheck} title="Sin roles en el catálogo" />
            </Card>
        );
    }

    return (
        <Card>
            <CardHeader
                title="Roles"
                subtitle="Cada rol define los permisos base que hereda una persona."
                action={<Badge tone="info">{roles.length}</Badge>}
            />
            <div className="tabla-envuelta">
                <table className="tabla-listado">
                    <thead>
                        <tr>
                            <th className="table-th">Rol</th>
                            <th className="table-th">Ámbito</th>
                            <th className="table-th table-th-centro">Usuarios</th>
                            <th className="table-th">Permisos del rol</th>
                        </tr>
                    </thead>
                    <tbody>
                        {roles.map((rol) => (
                            <tr key={rol.codigo} className="table-row">
                                <td className="table-td celda-titulo">
                                    <span className="config-usuario">
                                        <span className="config-usuario-nombre">{rol.nombre}</span>
                                        <span className="config-permiso-codigo">{rol.codigo}</span>
                                    </span>
                                </td>
                                <td className="table-td">
                                    <Badge tone={rol.ambito === 'GLOBAL' ? 'info' : 'neutral'}>
                                        {rol.ambito === 'GLOBAL' ? 'Global' : 'Por secretaría'}
                                    </Badge>
                                </td>
                                <td className="table-td table-td-centro">{rol.usuarios}</td>
                                <td className="table-td">
                                    <span className="config-badges">
                                        {(rol.permisos ?? []).map((codigo) => (
                                            <Badge key={codigo} tone="neutral">{codigo}</Badge>
                                        ))}
                                    </span>
                                </td>
                            </tr>
                        ))}
                    </tbody>
                </table>
            </div>
        </Card>
    );
}

function Permisos() {
    const { data: permisos, isLoading, isError, refetch } = usePermisosAcceso();
    const definirModulo = useDefinirModulo();

    if (isLoading) {
        return <Cargando titulo="Permisos" subtitulo="Cargando el catálogo de permisos." />;
    }
    if (isError) {
        return <Fallo onRetry={() => refetch()} />;
    }
    if (!permisos || permisos.length === 0) {
        return (
            <Card>
                <EmptyState icon={KeyRound} title="Sin permisos en el catálogo" />
            </Card>
        );
    }

    return (
        <Card>
            <CardHeader
                title="Permisos"
                subtitle="Catálogo de acciones que se pueden conceder o denegar por persona."
                action={<Badge tone="info">{permisos.length}</Badge>}
            />
            {agruparPorModulo(permisos).map(([modulo, lista]) => (
                <div key={modulo} className="config-grupo">
                    <div className="config-grupo-encabezado">
                        <p className="micro-label micro-label-encabezado">{modulo}</p>
                        <label className="config-habilitador-vista">
                            <input
                                type="checkbox"
                                checked={lista[0]?.moduloActivo === true}
                                disabled={definirModulo.isPending}
                                onChange={(event) => definirModulo.mutate({
                                    codigo: lista[0]?.modulo,
                                    activo: event.target.checked,
                                })}
                            />
                            Vista habilitada
                        </label>
                    </div>
                    <div className="tabla-envuelta">
                        <table className="tabla-interna">
                            <thead>
                                <tr>
                                    <th className="table-th table-th-compacta">Permiso</th>
                                    <th className="table-th table-th-compacta">Código</th>
                                    <th className="table-th table-th-compacta table-th-derecha">Estado</th>
                                </tr>
                            </thead>
                            <tbody>
                                {lista.map((permiso) => (
                                    <tr key={permiso.codigo}>
                                        <td className="table-td table-td-compacta">{permiso.nombre}</td>
                                        <td className="table-td table-td-compacta config-permiso-codigo">
                                            {permiso.codigo}
                                        </td>
                                        <td className="table-td table-td-compacta table-td-derecha">
                                            <Badge tone={permiso.activo ? 'success' : 'neutral'} dot={permiso.activo}>
                                                {permiso.activo ? 'Activo' : 'Inactivo'}
                                            </Badge>
                                        </td>
                                    </tr>
                                ))}
                            </tbody>
                        </table>
                    </div>
                </div>
            ))}
        </Card>
    );
}

/** Traduce el fallo del cambio a algo que se pueda leer en la pestaña. */
function motivoDeFallo(error) {
    if (error?.status === 400) {
        return 'El backend rechazó el cambio: revisa que el perfil destino esté completo en el archivo .env.';
    }
    if (error?.status === 403) {
        return 'No tienes el permiso USUARIOS_ADMINISTRAR para mover la base de datos.';
    }
    if (error?.status === 0) {
        return 'No fue posible conectar con el backend.';
    }
    return error?.message || 'No fue posible cambiar la base de datos.';
}

/**
 * El switch de base de datos: mueve el backend y el CDC juntos hacia el otro perfil.
 * Si el perfil destino no esta completo en el .env el interruptor queda quieto, para no
 * dejar el sistema apuntando a un destino a medias.
 */
function BaseDatos() {
    const { data: estado, isLoading, isError, refetch } = useBaseDatos();
    const cambiar = useCambiarBaseDatos();

    if (isLoading) {
        return <Cargando titulo="Base de datos" subtitulo="Cargando los perfiles de conexión." />;
    }
    if (isError) {
        return (
            <Fallo
                onRetry={() => refetch()}
                titulo="No fue posible cargar la configuración de base de datos"
                mensaje="El backend no respondió con los perfiles disponibles."
            />
        );
    }

    const activa = estado.activa;
    const perfiles = estado.perfiles ?? [];
    const nombreActiva = perfiles.find((perfil) => perfil.id === activa)?.nombre ?? `Perfil ${activa}`;
    const destino = activa === 'A' ? 'B' : 'A';
    const perfilDestino = perfiles.find((perfil) => perfil.id === destino);
    const disponible = Boolean(perfilDestino?.configurado && perfilDestino?.cdcConfigurado);
    const lado = (id) => (id === activa
        ? 'config-base-lado config-base-lado-activo'
        : 'config-base-lado');

    return (
        <>
            <Card>
                <CardHeader
                    title="Base de datos"
                    subtitle="El backend consulta y el CDC escucha la base seleccionada. La elección se guarda en el servidor y sobrevive a un reinicio."
                    action={<Badge tone="info">{nombreActiva}</Badge>}
                />

                <div className="config-base">
                    <span className={lado('A')}>Perfil A</span>
                    <label className="interruptor">
                        <input
                            type="checkbox"
                            checked={activa === 'B'}
                            disabled={cambiar.isPending || !disponible}
                            aria-label={`Cambiar la base de datos al perfil ${destino}`}
                            onChange={(event) => cambiar.mutate(event.target.checked ? 'B' : 'A')}
                        />
                        <span className="interruptor-pista">
                            <span className="interruptor-pestana" />
                        </span>
                    </label>
                    <span className={lado('B')}>{perfiles.find((perfil) => perfil.id === 'B')?.nombre ?? 'Perfil B'}</span>
                </div>

                {!disponible ? (
                    <p className="config-aviso">
                        El perfil {destino} no está completo en el servidor: faltan la URL, la
                        contraseña o el host del CDC en el archivo .env.
                    </p>
                ) : null}
                {cambiar.isError ? (
                    <p className="config-aviso">{motivoDeFallo(cambiar.error)}</p>
                ) : null}
                {!estado.cdcHabilitado ? (
                    <p className="config-base-nota">
                        El CDC está apagado: el cambio alcanza solo a las consultas del backend.
                    </p>
                ) : null}
            </Card>

            <div className="config-base-perfiles">
                {perfiles.map((perfil) => (
                    <PerfilBase key={perfil.id} perfil={perfil} activo={perfil.id === activa} />
                ))}
            </div>
        </>
    );
}

/** A donde apunta cada perfil. Nunca trae las claves: solo lo que sirve para reconocer el destino. */
function PerfilBase({ perfil, activo }) {
    const incompleto = !perfil.configurado || !perfil.cdcConfigurado;
    return (
        <Card>
            <CardHeader
                title={perfil.nombre}
                subtitle={activo ? 'Base en uso ahora' : 'Disponible para el cambio'}
                action={(
                    <Badge tone={activo ? 'success' : 'neutral'} dot={activo}>
                        {activo ? 'Activo' : 'Inactivo'}
                    </Badge>
                )}
            />
            <div className="config-grupo">
                <dl className="config-base-fichas">
                    <div className="config-base-ficha">
                        <dt>Consultas (JDBC)</dt>
                        <dd>{perfil.jdbcUrl || 'Sin configurar'}</dd>
                    </div>
                    <div className="config-base-ficha">
                        <dt>CDC (pgoutput)</dt>
                        <dd>
                            {perfil.cdcHost
                                ? `${perfil.cdcHost}:${perfil.cdcPort} / ${perfil.cdcDb || '—'}`
                                : 'Sin configurar'}
                        </dd>
                    </div>
                    <div className="config-base-ficha">
                        <dt>Usuarios</dt>
                        <dd>{perfil.jdbcUser || '—'} · {perfil.cdcUser || '—'}</dd>
                    </div>
                    <div className="config-base-ficha">
                        <dt>Conexiones SQL compartidas (sin CDC)</dt>
                        <dd>{perfil.jdbcPool}</dd>
                    </div>
                </dl>
                {incompleto ? (
                    <p className="config-aviso">
                        Perfil incompleto: revisa las variables{' '}
                        {perfil.id === 'B' ? 'SUPERVISA_B_*' : 'SUPERVISA_*'} en el archivo .env.
                    </p>
                ) : null}
            </div>
        </Card>
    );
}
