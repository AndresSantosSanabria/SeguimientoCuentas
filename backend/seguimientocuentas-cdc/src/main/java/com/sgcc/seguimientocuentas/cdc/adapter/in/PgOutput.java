package com.sgcc.seguimientocuentas.cdc.adapter.in;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sgcc.seguimientocuentas.cdc.application.CdcEventService;
import com.sgcc.seguimientocuentas.contratos.application.ContratoResumenIndex;
import org.postgresql.replication.LogSequenceNumber;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Protocolo pgoutput v1 en modo texto. Cada flujo tiene su propio catalogo de relaciones. */
final class PgOutput {
    private record Columna(String nombre, int tipo) {}
    private record Relacion(String nombre, Columna[] columnas) {}
    private final Map<Integer, Relacion> relaciones = new HashMap<>();
    private final Set<String> tablas = Set.copyOf(ContratoResumenIndex.tablasRequeridas());
    private final CdcEventService eventos;

    PgOutput(CdcEventService eventos) {
        this.eventos = eventos;
    }

    // Solo se confirma el LSN de una transaccion completa.
    LogSequenceNumber recibir(ByteBuffer b) {
        char mensaje = (char) b.get();
        switch (mensaje) {
            case 'R' -> relacion(b);
            case 'I', 'U', 'D' -> cambio(mensaje, b);
            case 'C' -> {
                b.get(); // flags
                b.getLong(); // commit LSN
                return LogSequenceNumber.valueOf(b.getLong());
            }
            case 'B', 'Y', 'O' -> { } // inicio, tipo y origen
            case 'T' -> throw new IllegalStateException("TRUNCATE requiere reconstruir el indice");
            default -> throw new IllegalStateException("Mensaje pgoutput desconocido: " + mensaje);
        }
        return null;
    }

    private void relacion(ByteBuffer b) {
        int id = b.getInt();
        String nombre = cadena(b) + "." + cadena(b);
        b.get(); // replica identity
        Columna[] columnas = new Columna[Short.toUnsignedInt(b.getShort())];
        for (int i = 0; i < columnas.length; i++) {
            b.get(); // flags de clave
            columnas[i] = new Columna(cadena(b), b.getInt());
            b.getInt(); // modificador de tipo
        }
        relaciones.put(id, new Relacion(nombre, columnas));
    }

    private void cambio(char mensaje, ByteBuffer b) {
        Relacion r = relaciones.get(b.getInt());
        if (r == null) throw new IllegalStateException("Falta la relacion de pgoutput");
        if (!tablas.contains(r.nombre())) return;
        char marca = (char) b.get();
        ObjectNode anterior = null;
        if (marca == 'K' || marca == 'O') {
            anterior = fila(b, r, null);
            if (mensaje == 'D') {
                eventos.procesarFila(r.nombre(), "d", anterior);
                return;
            }
            marca = (char) b.get();
        }
        if (marca != 'N') throw new IllegalStateException("Tupla pgoutput inesperada");
        eventos.procesarFila(r.nombre(), mensaje == 'I' ? "c" : "u", fila(b, r, anterior));
    }

    private static ObjectNode fila(ByteBuffer b, Relacion r, ObjectNode anterior) {
        ObjectNode fila = JsonNodeFactory.instance.objectNode();
        if (Short.toUnsignedInt(b.getShort()) != r.columnas().length) {
            throw new IllegalStateException("Cambio de columnas en " + r.nombre());
        }
        for (Columna c : r.columnas()) {
            String nombre = c.nombre();
            switch ((char) b.get()) {
                case 'n' -> fila.putNull(nombre);
                case 'u' -> {
                    // TOAST sin cambios. Con REPLICA IDENTITY FULL se dispone del dato anterior.
                    if (anterior != null) fila.set(nombre, anterior.get(nombre));
                }
                case 't' -> {
                    String valor = texto(b, b.getInt());
                    switch (c.tipo()) {
                        case 16 -> fila.put(nombre, "t".equals(valor));
                        case 20, 21, 23 -> fila.put(nombre, Long.parseLong(valor));
                        case 700, 701, 1700 -> {
                            try {
                                fila.put(nombre, new java.math.BigDecimal(valor));
                            } catch (NumberFormatException especial) {
                                fila.put(nombre, valor);
                            }
                        }
                        case 1114, 1184 -> fila.put(nombre, valor.replace(' ', 'T'));
                        default -> fila.put(nombre, valor);
                    }
                }
                default -> throw new IllegalStateException("Se esperaba pgoutput en modo texto");
            }
        }
        return fila;
    }

    private static String cadena(ByteBuffer b) {
        int fin = b.position();
        while (b.get(fin) != 0) fin++;
        String valor = texto(b, fin - b.position());
        b.get();
        return valor;
    }

    private static String texto(ByteBuffer b, int longitud) {
        if (longitud < 0 || longitud > b.remaining()) throw new IllegalArgumentException("Longitud WAL invalida");
        byte[] bytes = new byte[longitud];
        b.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
