package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe.Business;
import com.datacube.httpdebug.protocol.RequestMethod;
import com.datacube.httpdebug.tools.DataCheck;
import com.datacube.httpdebug.tools.LogTimeline;
import com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import com.datacube.spi.model.DbType;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/** An untrusted, read-only report. It is never an ExchangeResult, authorization or runnable request. */
public record HandoffBrief(String templateCode, Environment environment, Risk risk, String method,
                           Instant started, long millis, String result, String next, List<String> observations) {
    public static final int LIMIT = 32 * 1024;
    private static final Pattern SUMMARY = Pattern.compile(
            "(?:HTTP ([1-5][0-9]{2}) · )?([^·\\n]{1,48}) · ([^·\\n]{1,24}) · ([0-9]{1,8}) ms( · 后台未完全释放)?");
    private static final Pattern QUERY = Pattern.compile(
            "同现场查询  ([a-f0-9]{12}) · (\\S{20,30})\\nHTTP ([1-5][0-9]{2}) · ([^\\n]{1,16})\\n[^\\n]+");
    private static final Pattern LOG = Pattern.compile(
            "本机日志 · (\\S{20,30}) 至 (\\S{20,30}) · 无偏移时间按 (\\S{1,96})\\n"
                    +"标识命中  窗内 (\\d{1,8}) 行 · 窗外 (\\d{1,8}) 行 · 时间待核实 (\\d{1,8}) 行\\n[^\\n]+");

    public HandoffBrief { observations = List.copyOf(observations); }
    public boolean dispatched() { return !method.equals("未派发"); }

    public static HandoffBrief read(String raw) {
        JsonMessage.utf8(raw,LIMIT);
        try {
            String normalized = raw.replace("\r\n","\n");
            if (normalized.endsWith("\n")) normalized = normalized.substring(0,normalized.length()-1);
            String[] parts = normalized.split("\n\n",10);
            require(parts.length <= 9);
            var lines = parts[0].split("\n",-1);
            require(lines.length == 7 && lines[0].equals("DataCube · 联调交接"));
            String code = field(lines[1],"协议版本标识");
            require(code.equals("临时请求") || code.matches("[a-f0-9]{12}"));
            String[] target = field(lines[2],"环境").split(" · ",-1);
            require(target.length==2);
            var environment = label(Environment.values(),target[0]);
            var risk = label(Risk.values(),target[1]);
            var start = time(field(lines[3],"开始"));
            String method = field(lines[4],"方法");
            boolean sent = !method.equals("未派发");
            if (sent) {
                var action = RequestMethod.parse(method);
                require(action.portable() || code.equals("临时请求") && environment != Environment.PRODUCTION);
                require(!action.requiresWrite() || risk == Risk.WRITE);
            }
            String result = field(lines[5],"结果");
            var m = SUMMARY.matcher(result);
            require(m.matches());
            int http = m.group(1)==null ? 0 : Integer.parseInt(m.group(1));
            var state = Arrays.stream(ExchangeResult.State.values()).filter(s -> s.label.equals(m.group(2))).findFirst().orElseThrow();
            Business business = switch (m.group(3)) {
                case "业务通过" -> Business.ACCEPTED;
                case "业务未通过" -> Business.REJECTED;
                default -> Business.UNKNOWN;
            };
            long millis = Long.parseLong(m.group(4));
            require(millis<=86_400_000 && (sent || http==0 && parts.length==1));
            require(state!=ExchangeResult.State.RESPONSE || http!=0);
            require(state!=ExchangeResult.State.METADATA || sent && http!=0 && RequestMethod.parse(method).metadata());
            require(state!=ExchangeResult.State.UPLOAD || !sent && code.equals("临时请求") && environment!=Environment.PRODUCTION);
            require(!method.equals("HEAD") || business == Business.UNKNOWN);
            require(business==Business.UNKNOWN || state==ExchangeResult.State.RESPONSE && http>=200 && http<300);
            require(result.equals(ExchangeResult.summary(http,state,sent,business,millis,m.group(5)==null)));
            String next = ExchangeResult.nextStep(sent,business,http,risk,state);
            require(next.equals(field(lines[6],"下一步")));
            var notes = new ArrayList<String>();
            for (int i=1;i<parts.length;i++) {
                String prefix = "补充观察 "+i+" · 人工关联\n";
                require(parts[i].startsWith(prefix));
                String note = parts[i].substring(prefix.length());
                require(validObservation(note,start,millis));
                notes.add(note);
            }
            return new HandoffBrief(code,environment,risk,method,start,millis,result,next,notes);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("未识别完整的 DataCube 交接单，或内容不一致。请使用原始脱敏导出，勿附加自由文本。");
        }
    }

    private static String field(String line,String name) {
        String prefix = name+"  ";
        require(line.startsWith(prefix));
        return line.substring(prefix.length());
    }

    private static <E> E label(E[] choices,String text) {
        return Arrays.stream(choices).filter(v -> v.toString().equals(text)).findFirst().orElseThrow();
    }

    private static Instant time(String text) {
        var instant = Instant.parse(text);
        require(text.matches("[0-9]{4}-.*") && text.equals(instant.toString()));
        return instant;
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException();
    }

    public static String queryNote(String templateId,Instant captured,int status,Business business) {
        if (!templateId.matches("[a-f0-9]{12}")) throw new IllegalArgumentException("查询模板版本标识无效");
        String outcome = switch (business) {
            case ACCEPTED -> "符合查询成功条件";
            case REJECTED -> "未符合查询成功条件";
            case UNKNOWN -> "查询业务结果未知";
        };
        return "同现场查询  "+templateId+" · "+captured+"\nHTTP "+status+" · "+outcome
                +"\n仅说明这次查询的结果。原业务是否完成仍需独立核实。";
    }

    public static String sampleNote(PublicSample.Result outcome) {
        return "本版模板 · 本机公开对照文件 · "+outcome.label()
                +"\n文件来源需人工核实。此项仅说明样例核对结果，不能确定实发请求的验签结果。";
    }

    private static boolean validObservation(String note,Instant start,long elapsed) {
        if (note.startsWith("只读核对  ")) {
            String[] lines = note.split("\n",-1);
            if (lines.length!=2) return false;
            time(field(lines[0],"只读核对"));
            for (var kind : DataCheck.Cache.values()) if (lines[1].equals(kind.summary())) return true;
            for (var db : List.of(DbType.ORACLE,DbType.POSTGRESQL)) {
                for (int n=0;n<=21;n++) for (boolean clipped : List.of(false,true)) {
                    if (lines[1].equals(new DataCheck.Rows(db,Math.min(n,20),n==21,clipped).summary())) return true;
                }
            }
            return false;
        }
        if (note.startsWith("本版模板")) {
            return Arrays.stream(PublicSample.Result.values()).anyMatch(s -> note.equals(sampleNote(s)));
        }
        var query = QUERY.matcher(note);
        if (query.matches()) {
            var captured = time(query.group(2));
            int http = Integer.parseInt(query.group(3));
            return Arrays.stream(Business.values()).filter(b -> b==Business.UNKNOWN || http>=200 && http<300)
                    .anyMatch(b -> note.equals(queryNote(query.group(1),captured,http,b)));
        }
        var logs = LOG.matcher(note);
        if (!logs.matches()) return false;
        long margin = Duration.between(time(logs.group(1)),start).getSeconds();
        require(margin>=0 && margin<=3600);
        var window = LogTimeline.Window.around(start,elapsed,Long.toString(margin),logs.group(3));
        var counts = new LogTimeline.Counts(window,Integer.parseInt(logs.group(4)),Integer.parseInt(logs.group(5)),
                Integer.parseInt(logs.group(6)));
        return note.equals(counts.summary());
    }

    @Override public String toString() { return "只读交接摘要"; }
}
