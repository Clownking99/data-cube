package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson;
import com.datacube.spi.model.DbType;
import java.util.*;
import java.util.function.Function;
import static com.datacube.agent.catalog.AgentStructureSnapshot.json;
import static com.datacube.agent.catalog.PreviewPlans.*;

/** Local raw-row template format. All object and column IDs come from the new host preparation. */
public final class ReportTemplate {
    private static final String VERSION = "DATACUBE_RAW_ROWS_V1";
    private static final List<String> TYPE_FIELDS = List.of("type","type_schema","type_visibility","type_category",
            "length","length_unit","precision","precision_radix","scale","datetime_precision","nullable");

    public record Slot(String key, String column, Operator operator, String type, boolean acceptsEmpty) {}
    /** Identifies the field for local validation without retaining the entered text. */
    public static final class InvalidParameter extends IllegalArgumentException {
        private final Slot slot;
        private InvalidParameter(Slot slot) { super("Invalid template parameter"); this.slot=slot; }
        public Slot slot() { return slot; }
    }

    private record Filter(StrictJson.Value column, Operator operator, Slot slot) {}
    private final DbType db;
    private final String objectId;
    private final List<String> projection;
    private final List<Filter> filters;
    private final List<Sort> order;
    private final int maxRows;

    private ReportTemplate(DbType db, String objectId, List<String> projection, List<Filter> filters,
                           List<Sort> order, int maxRows) {
        var shape = new CatalogPreview.Draft(objectId,projection,List.of(),order,maxRows);
        this.db=db;
        this.objectId=objectId;
        this.projection=shape.projection();
        this.order=shape.order();
        this.filters=List.copyOf(filters);
        this.maxRows=maxRows;
    }

    int maxRows() { return maxRows; }

    public List<Slot> slots() { return filters.stream().map(Filter::slot).filter(Objects::nonNull).toList(); }

    public CatalogPreview.Draft draft(Map<String,String> inputs) {
        if (inputs == null || inputs.size() != slots().size()) throw bad();
        var conditions = new ArrayList<Condition>();
        for (var filter : filters) {
            var slot = filter.slot();
            Value value = null;
            if (slot != null) {
                if (!inputs.containsKey(slot.key())) throw bad();
                try { value = CatalogPreview.parseValue(db,filter.column(),inputs.get(slot.key())); }
                catch (AgentCatalogService.Failure invalid) { throw new InvalidParameter(slot); }
            }
            conditions.add(new Condition(text(filter.column(),"column_id"),filter.operator(),value));
        }
        return new CatalogPreview.Draft(objectId,projection,conditions,order,maxRows);
    }

    static byte[] encode(BoundPreviewPlans.Approved reviewed) {
        var plan = reviewed.plan();
        if (plan.purpose() != Purpose.RAW_ROWS) throw AgentCatalogService.fail(AgentCatalogService.Code.UNSUPPORTED_PREVIEW);
        var types = new LinkedHashMap<String,StrictJson.Value>();
        Function<String,String> name = id -> {
            var column = reviewed.referenced().get(id);
            types.put(column.name(), signature(column.observed()));
            return column.name();
        };
        var projection = plan.projection().stream().map(name).map(StrictJson::text).toList();
        var filters = new ArrayList<StrictJson.Value>();
        int slots = 0;
        for (var condition : plan.conditions()) {
            String column = name.apply(condition.columnId()), operator = condition.operator().name();
            filters.add(condition.value() == null ? json("column",column,"operator",operator)
                    : json("column",column,"operator",operator,"slot","p"+(++slots)));
        }
        var order = plan.order().stream().map(s -> json("column",name.apply(s.columnId()),"direction",s.direction().name())).toList();
        var document = json("version",VERSION,"database",reviewed.db().name(),"schema",reviewed.schema(),"table",reviewed.table(),
                "projection",StrictJson.array(projection),"conditions",StrictJson.array(filters),"order",StrictJson.array(order),
                "columns",StrictJson.object(types),"max_rows",plan.maxRows());
        try { return document.utf8(CatalogPreview.MAX_TEMPLATE_BYTES); }
        catch (com.datacube.agent.protocol.ProtocolException limited) {
            throw AgentCatalogService.fail(AgentCatalogService.Code.PREVIEW_LIMIT);
        }
    }

    static Plan bind(byte[] bytes, Map<String,String> inputs, DbType db, CatalogPreview.Prepared prepared) {
        try {
            if (bytes == null || bytes.length > CatalogPreview.MAX_TEMPLATE_BYTES || inputs == null || inputs.size() > 32) throw bad();
            var draft=inspect(bytes,db,prepared).draft(Map.copyOf(inputs));
            return new Plan(UUID.randomUUID().toString(),draft.objectId(),draft.projection(),draft.conditions(),draft.order(),
                    Purpose.RAW_ROWS,List.of(),draft.maxRows());
        } catch (AgentCatalogService.Failure safe) { throw safe; }
        catch (RuntimeException malformed) { throw bad(); }
    }

    static ReportTemplate inspect(byte[] bytes, DbType db, CatalogPreview.Prepared prepared) {
        try {
            if (bytes==null || bytes.length>CatalogPreview.MAX_TEMPLATE_BYTES) throw bad();
            return inspect(StrictJson.parse(bytes.clone(),CatalogPreview.MAX_TEMPLATE_BYTES),db,prepared.objects().at(0));
        } catch (AgentCatalogService.Failure safe) { throw safe; }
        catch (RuntimeException malformed) { throw bad(); }
    }

    private static ReportTemplate inspect(StrictJson.Value doc, DbType db, StrictJson.Value table) {
        if (!VERSION.equals(text(doc,"version"))) throw AgentCatalogService.fail(AgentCatalogService.Code.UNSUPPORTED_PREVIEW);
        keys(doc,"version","database","schema","table","projection","conditions","order","columns","max_rows");
        if (!db.name().equals(text(doc,"database")) || !text(table,"schema").equals(text(doc,"schema"))
                || !text(table,"name").equals(text(doc,"table")) || !"TABLE".equals(text(table,"kind"))) throw changed();
        var columns = new HashMap<String,StrictJson.Value>();
        var observed = field(table,"columns");
        for (int i=0; i<observed.size(); i++) {
            var column = observed.at(i);
            if (columns.put(text(column,"name"),column) != null) throw changed();
        }
        var types = field(doc,"columns");
        var used = new HashSet<String>();
        Function<String,StrictJson.Value> resolve = name -> {
            var column = columns.get(name);
            if (column == null || !signature(column).equals(field(types,name))) throw changed();
            used.add(name);
            return column;
        };
        var projection = new ArrayList<String>();
        for (var entry : array(doc,"projection",32)) projection.add(text(resolve.apply(entry.string()),"column_id"));
        var filters = new ArrayList<Filter>();
        int slots = 0;
        for (var entry : array(doc,"conditions",32)) {
            var op = Operator.valueOf(text(entry,"operator"));
            var column = resolve.apply(text(entry,"column"));
            Slot slot = null;
            if (op == Operator.IS_NULL || op == Operator.IS_NOT_NULL) {
                keys(entry,"column","operator");
            } else {
                keys(entry,"column","operator","slot");
                String key = "p"+(++slots);
                if (!key.equals(text(entry,"slot"))) throw bad();
                var type=PreviewType.column(db,column);
                slot=new Slot(key,text(column,"name"),op,text(column,"type"),type.kind()==PreviewType.Kind.TEXT && !type.oracle());
            }
            filters.add(new Filter(column,op,slot));
        }
        var order = new ArrayList<Sort>();
        for (var entry : array(doc,"order",8)) {
            keys(entry,"column","direction");
            var column = resolve.apply(text(entry,"column"));
            order.add(new Sort(text(column,"column_id"),Direction.valueOf(text(entry,"direction"))));
        }
        if (!types.fieldNames().equals(used)) throw bad();
        return new ReportTemplate(db,text(table,"object_id"),projection,filters,order,field(doc,"max_rows").integer().intValueExact());
    }

    private static StrictJson.Value signature(StrictJson.Value column) {
        var result = new LinkedHashMap<String,StrictJson.Value>();
        for (String key : TYPE_FIELDS) result.put(key,field(column,key));
        return StrictJson.object(result);
    }

    private static void keys(StrictJson.Value object, String... names) {
        if (!object.isObject() || !object.fieldNames().equals(Set.of(names))) throw bad();
    }

    private static List<StrictJson.Value> array(StrictJson.Value object, String key, int max) {
        var value = field(object,key);
        if (!value.isArray() || value.size() > max) throw bad();
        var entries = new ArrayList<StrictJson.Value>(value.size());
        for (int i=0; i<value.size(); i++) entries.add(value.at(i));
        return entries;
    }

    private static StrictJson.Value field(StrictJson.Value object, String key) { return object.field(key).orElseThrow(PreviewPlans::bad); }
    private static String text(StrictJson.Value object, String key) { return field(object,key).string(); }
    private static AgentCatalogService.Failure changed() { return AgentCatalogService.fail(AgentCatalogService.Code.CHANGED); }
}
