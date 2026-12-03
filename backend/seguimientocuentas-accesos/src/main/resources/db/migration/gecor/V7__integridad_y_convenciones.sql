-- V7: integridad de datos y convencion de fechas.
--
-- El esquema ya cumplia la primera, la segunda y la tercera forma normal: no hay grupos
-- repetidos, no hay dependencias parciales y ninguna columna no clave depende de otra.
-- Lo que faltaba era la coherencia entre tablas y las garantias a nivel de datos.
--
-- Cuatro cambios, todos idempotentes, para que el mismo archivo sirva tanto en una base
-- limpia (Flyway, primera corrida) como sobre una base que ya tenga estos cambios:
--
--   1. Un correo por persona. Sin esto, dos cuentas de Keycloak con el mismo correo se
--      cuelan dos veces en la pantalla de Configuracion.
--   2. Formato minimo del correo: si no trae arroba, no es un correo.
--   3. gecor.ingreso pasa a la convencion de fechas del resto del esquema: lo que hoy es
--      "fecha" se llama "creado_en", igual que en las demas tablas. Es una tabla de
--      registro, por eso lleva solo creado_en y no actualizado_en: nadie edita un ingreso.
--   4. v_usuario se recrea apuntando a la columna nueva.
--
-- Nada de esto cambia lo que guarda la base: solo agrega garantias y unifica nombres.


-- ---------------------------------------------------------------------------
-- 1. Un correo por persona.
--
-- Es un indice unico parcial: solo exige unicidad cuando hay correo. Quien entre sin
-- claim de email (correo NULL o vacio) no choca con nadie.
-- La expresion lower(btrim(correo)) es la que ya usa la aplicacion al promover
-- administradores, asi que el indice le sirve tal cual.
-- ---------------------------------------------------------------------------
CREATE UNIQUE INDEX IF NOT EXISTS uq_usuario_correo
    ON gecor.usuario (lower(btrim(correo)))
    WHERE correo IS NOT NULL AND btrim(correo) <> '';


-- ---------------------------------------------------------------------------
-- 2. Formato minimo del correo.
--
-- Se permite NULL y el vacio (un token sin email no debe tumbar el ingreso); lo que no
-- se permite es guardar algo que ni siquiera trae arroba.
-- ---------------------------------------------------------------------------
ALTER TABLE gecor.usuario DROP CONSTRAINT IF EXISTS ck_usuario_correo;
ALTER TABLE gecor.usuario ADD CONSTRAINT ck_usuario_correo
    CHECK (correo IS NULL OR btrim(correo) = '' OR position('@' in correo) > 0);


-- ---------------------------------------------------------------------------
-- 3. Convencion de fechas en gecor.ingreso: fecha -> creado_en.
--
-- El renombrar la columna no rompe el indice existente (los indices siguen a la columna,
-- no al nombre); lo que si hay que ajustar es el nombre del indice, que ya no habla de
-- "fecha".
-- El INSERT de la aplicacion nombra sus columnas (keycloak_id, origen), asi que no se
-- toca ningun codigo.
-- ---------------------------------------------------------------------------
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'gecor'
          AND table_name   = 'ingreso'
          AND column_name  = 'fecha'
    ) THEN
        ALTER TABLE gecor.ingreso RENAME COLUMN fecha TO creado_en;
    END IF;
END $$;

ALTER INDEX IF EXISTS gecor.idx_ingreso_usuario_fecha
    RENAME TO idx_ingreso_usuario_creado_en;


-- ---------------------------------------------------------------------------
-- 4. La vista con la convencion nueva.
--
-- Se recrea completa porque el texto de la vista guardado en el catalogo sigue nombrando
-- la columna vieja. Se conserva el mismo orden de columnas: GecorRepositorio.usuarios()
-- las selecciona por nombre y cualquier consulta SELECT * sigue funcionando igual.
-- ---------------------------------------------------------------------------
DROP VIEW IF EXISTS gecor.v_usuario;

CREATE VIEW gecor.v_usuario AS
SELECT u.keycloak_id,
       u.nombre,
       u.correo,
       u.activo,
       u.creado_en,
       u.actualizado_en,
       r.id     AS rol_id,
       r.codigo AS rol_codigo,
       r.nombre AS rol_nombre,
       (SELECT max(i.creado_en) FROM gecor.ingreso i WHERE i.keycloak_id = u.keycloak_id) AS ultimo_ingreso
FROM gecor.usuario u
LEFT JOIN gecor.rol r ON r.id = u.rol_id;
