package agent.a0;

import java.math.*;
import java.time.*;
import java.util.*;

/** Fixed fixture interpreter, not an SQL parser. Never reads expected* properties. */
final class ReportFixture {
    private static BigDecimal amount(Object value){return new BigDecimal(value.toString());}
    private static String money(BigDecimal value){return value.setScale(2,RoundingMode.UNNECESSARY).toPlainString();}
    static Map<String,Object> monthly(Map<String,Object> fixture) {
        record Totals(BigDecimal sales,BigDecimal cost,boolean unknownCost){}
        Map<String,Totals> groups=new TreeMap<>();List<Object> unallocated=new ArrayList<>();List<String> warnings=new ArrayList<>();
        for(var order:Json.rows(fixture.get("orders"))){
            if(!"PAID".equals(order.get("status")))continue;
            String id=order.get("id").toString();BigDecimal sales=BigDecimal.ZERO,cost=BigDecimal.ZERO;boolean unknown=false;
            for(var line:Json.rows(fixture.get("lines")))if(id.equals(line.get("orderId"))){
                BigDecimal quantity=amount(line.get("quantity"));sales=sales.add(quantity.multiply(amount(line.get("unitPrice"))));
                if(line.get("unitCost")==null)unknown=true;else cost=cost.add(quantity.multiply(amount(line.get("unitCost"))));
            }
            for(var refund:Json.rows(fixture.get("refunds")))if(id.equals(refund.get("orderId")) && Instant.parse(refund.get("at").toString()).isBefore(OffsetDateTime.parse("2026-04-01T00:00:00+08:00").toInstant())){
                sales=sales.subtract(amount(refund.get("amount")));cost=cost.subtract(amount(refund.get("returnedCost")));
            }
            if(order.get("paidAt")==null){unallocated.add(Map.of("orderId",id,"netSales",money(sales),"reason","missing_paid_at"));warnings.add("missing_paid_at:"+id);continue;}
            String month=YearMonth.from(Instant.parse(order.get("paidAt").toString()).atOffset(ZoneOffset.ofHours(8))).toString();String key=month+"/"+order.get("customerId");
            Totals old=groups.getOrDefault(key,new Totals(BigDecimal.ZERO,BigDecimal.ZERO,false));groups.put(key,new Totals(old.sales.add(sales),old.cost.add(cost),old.unknownCost||unknown));
            if(unknown)warnings.add("missing_cost:"+id);
        }
        List<Object> rows=new ArrayList<>();
        groups.forEach((key,total)->{
            Map<String,Object> row=new LinkedHashMap<>();String[] identity=key.split("/");row.put("month",identity[0]);row.put("customerId",identity[1]);row.put("netSales",money(total.sales));
            row.put("netCost",total.unknownCost?null:money(total.cost));row.put("grossProfit",total.unknownCost?null:money(total.sales.subtract(total.cost)));
            row.put("marginPct",total.unknownCost||total.sales.signum()==0?null:total.sales.subtract(total.cost).multiply(new BigDecimal("100")).divide(total.sales,2,RoundingMode.HALF_UP).toPlainString());rows.add(row);
        });
        return Map.of("rows",rows,"unallocated",unallocated,"warnings",warnings,"metricRevision","net-sales-1","synthetic",true);
    }
}
