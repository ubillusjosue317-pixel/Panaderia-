package com.utp.panaderia.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.utp.panaderia.model.EstadoPedido;
import com.utp.panaderia.model.Pedido;
import com.utp.panaderia.repository.PedidoRepository;
import com.utp.panaderia.repository.VentaRepository;

// Resumen para el dashboard del administrador: junta las ventas cargadas por Excel
// y los pedidos hechos en la pagina (sin contar los cancelados).
@Service
public class DashboardVentasService {

    public record Barra(String etiqueta, BigDecimal valor, int porcentaje) {
    }

    public record Dashboard(
            BigDecimal total,
            int operaciones,
            BigDecimal ticketPromedio,
            int unidades,
            int porcentajeWeb,
            BigDecimal totalWeb,
            BigDecimal totalExcel,
            List<Barra> topProductos,
            List<Barra> porMes,
            List<Barra> ranking,
            BigDecimal ultimos14Dias,
            String puntosArea) {
    }

    private record Linea(LocalDate fecha, String producto, int cantidad, BigDecimal total, boolean web) {
    }

    @Autowired
    private VentaRepository ventaRepository;

    @Autowired
    private PedidoRepository pedidoRepository;

    @Transactional(readOnly = true)
    public Dashboard armar() {
        List<Linea> lineas = new ArrayList<>();
        int operaciones = 0;

        for (var v : ventaRepository.findAll()) {
            lineas.add(new Linea(v.getFecha(), v.getProducto(), v.getCantidad(), v.getTotal(), false));
            operaciones++;
        }
        for (Pedido p : pedidoRepository.listarParaAdmin(null)) {
            if (EstadoPedido.CANCELADO.equals(p.getEstado().getNombre())) {
                continue;
            }
            operaciones++;
            LocalDate dia = p.getFechaPedido().toLocalDate();
            for (var d : p.getDetalles()) {
                lineas.add(new Linea(dia, d.getProducto().getNombre(), d.getCantidad(), d.getSubtotal(), true));
            }
        }

        BigDecimal total = suma(lineas, null);
        BigDecimal totalWeb = suma(lineas, true);
        BigDecimal totalExcel = suma(lineas, false);
        int unidades = lineas.stream().mapToInt(Linea::cantidad).sum();
        BigDecimal ticket = operaciones == 0 ? BigDecimal.ZERO
                : total.divide(BigDecimal.valueOf(operaciones), 2, RoundingMode.HALF_UP);
        int porcentajeWeb = total.signum() == 0 ? 0
                : totalWeb.multiply(BigDecimal.valueOf(100)).divide(total, 0, RoundingMode.HALF_UP).intValue();

        // productos: ingresos y unidades
        Map<String, BigDecimal> ingresos = new LinkedHashMap<>();
        Map<String, Integer> cantidades = new LinkedHashMap<>();
        for (Linea l : lineas) {
            ingresos.merge(l.producto(), l.total(), BigDecimal::add);
            cantidades.merge(l.producto(), l.cantidad(), Integer::sum);
        }
        List<Barra> topProductos = barras(ingresos, 4);

        Map<String, BigDecimal> unidadesPorProducto = new LinkedHashMap<>();
        cantidades.forEach((k, v) -> unidadesPorProducto.put(k, BigDecimal.valueOf(v)));
        List<Barra> ranking = barras(unidadesPorProducto, 8);

        // ultimos 6 meses
        YearMonth actual = YearMonth.now();
        Map<YearMonth, BigDecimal> meses = new LinkedHashMap<>();
        for (int i = 5; i >= 0; i--) {
            meses.put(actual.minusMonths(i), BigDecimal.ZERO);
        }
        for (Linea l : lineas) {
            meses.computeIfPresent(YearMonth.from(l.fecha()), (k, v) -> v.add(l.total()));
        }
        BigDecimal maxMes = meses.values().stream().max(Comparator.naturalOrder()).orElse(BigDecimal.ZERO);
        List<Barra> porMes = new ArrayList<>();
        meses.forEach((mes, valor) -> porMes.add(new Barra(
                mes.getMonth().getDisplayName(TextStyle.SHORT, Locale.forLanguageTag("es")).replace(".", ""),
                valor, porcentaje(valor, maxMes))));

        // ultimos 14 dias (area)
        LocalDate hoy = LocalDate.now();
        BigDecimal[] dias = new BigDecimal[14];
        for (int i = 0; i < 14; i++) {
            dias[i] = BigDecimal.ZERO;
        }
        for (Linea l : lineas) {
            long atras = hoy.toEpochDay() - l.fecha().toEpochDay();
            if (atras >= 0 && atras < 14) {
                int pos = 13 - (int) atras;
                dias[pos] = dias[pos].add(l.total());
            }
        }
        BigDecimal ultimos = BigDecimal.ZERO;
        BigDecimal maxDia = BigDecimal.ZERO;
        for (BigDecimal d : dias) {
            ultimos = ultimos.add(d);
            maxDia = maxDia.max(d);
        }
        StringBuilder puntos = new StringBuilder("0,40");
        for (int i = 0; i < 14; i++) {
            double x = i * 100.0 / 13;
            double y = maxDia.signum() == 0 ? 38 : 38 - dias[i].doubleValue() / maxDia.doubleValue() * 34;
            puntos.append(' ').append(String.format(Locale.ROOT, "%.1f,%.1f", x, y));
        }
        puntos.append(" 100,40");

        return new Dashboard(total, operaciones, ticket, unidades, porcentajeWeb, totalWeb, totalExcel,
                topProductos, porMes, ranking, ultimos, puntos.toString());
    }

    private static BigDecimal suma(List<Linea> lineas, Boolean web) {
        return lineas.stream().filter(l -> web == null || l.web() == web)
                .map(Linea::total).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static int porcentaje(BigDecimal valor, BigDecimal maximo) {
        return maximo.signum() == 0 ? 0
                : valor.multiply(BigDecimal.valueOf(100)).divide(maximo, 0, RoundingMode.HALF_UP).intValue();
    }

    private static List<Barra> barras(Map<String, BigDecimal> datos, int limite) {
        List<Map.Entry<String, BigDecimal>> orden = datos.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed())
                .limit(limite).toList();
        BigDecimal max = orden.isEmpty() ? BigDecimal.ZERO : orden.get(0).getValue();
        List<Barra> res = new ArrayList<>();
        for (var e : orden) {
            res.add(new Barra(e.getKey(), e.getValue(), porcentaje(e.getValue(), max)));
        }
        return res;
    }
}
