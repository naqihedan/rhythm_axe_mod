package name.rhythm_axe_mod.music;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import name.rhythm_axe_mod.music.TimingGrid.Point;

/** 旧锚点仅在读入时解析。修改只落在编辑器工作副本，保存和撤销沿用数据包。 */
public final class TimingData {
    private static final Identifier EDITOR = Identifier.parse("rhythm_axe:maps.editor");

    private static int tick(CompoundTag p) { return p.getIntOr("time",0); }
    private static Point plain(CompoundTag p) {
        return Point.plain(tick(p), p.getDoubleOr("bpm",0), p.getIntOr("tpb",0));
    }

    // 输入长度来自已存的刻坐标。旧锚点把补偿写在左端，新锚点写在右端。
    public static List<Point> read(ListTag list, int offset) {
        var result = new ArrayList<Point>(list.size());
        double elapsed = 0;
        for (int i = 0; i < list.size(); i++) {
            var a = list.getCompoundOrEmpty(i);
            var b = i+1 < list.size() ? list.getCompoundOrEmpty(i+1) : new CompoundTag();
            int t = a.getIntOr("time", 0), length = b.getIntOr("time",t) - t;
            int z = a.getIntOr("compensation_ticks",0);
            boolean free = "free".equals(a.getStringOr("mode","uniform"));
            Point p = Point.plain(t,a.getDoubleOr("bpm",0),a.getIntOr("tpb",0));
            if (b.contains("music_time") && length > 0) {
                double end = b.getDoubleOr("music_time",0) + offset;
                if (b.contains("compensation")) {
                    int policy = b.getIntOr("compensation",-2);
                    int whole = (int)Math.floor((end-elapsed)/p.step()+1e-10);
                    p = p.split(length, end-elapsed, (policy < 0 ? 4 : policy) + length-whole, policy == -1);
                } else p = p.split(length, end - elapsed, Math.max(1,z), free);
                elapsed = end;
            } else {
                double x = a.getDoubleOr("remainder_ms",0);
                int y = x == 0 ? 0 : z == 0 ? 1 : a.getIntOr("extra_tick",0);
                double duration = (length-y)*p.step()+x;
                if (free) duration = a.getDoubleOr("duration_ms",duration);
                p = new Point(t,p.bpm(),p.tpb(),x,y,z,free ? duration : 0);
                elapsed += duration;
            }
            result.add(p);
        }
        return result;
    }

    /** 旧余数谱先还原每个边界的音频位置。保留原来选的向上/向下取整，防止首次编辑跳刻。 */
    public static void migrate(ListTag points, int offset) {
        if (points.stream().noneMatch(t -> t instanceof CompoundTag a &&
                (a.contains("remainder_ms") || a.contains("mode") || a.contains("compensation_ticks")
                || a.contains("music_time") && !a.contains("compensation")))) return;
        var old = read(points, offset);
        var grid = new TimingGrid(old);
        for (int i=0; i<points.size(); i++) {
            var tag = points.getCompoundOrEmpty(i);
            if (i > 0 && !tag.contains("compensation")) {
                var prev = old.get(i-1);
                if (tag.contains("music_time") || prev.duration()>0 || prev.remainder()>0) {
                    tag.putDouble("music_time",grid.millis(tick(tag))-offset);
                    tag.putInt("compensation",prev.duration()>0 ? -1 : prev.remainder()>0 ? prev.tail() : -2);
                    double duration=grid.millis(tick(tag))-grid.millis(prev.tick());
                    if (Math.max(1,Math.round(duration/prev.step())) != tick(tag)-prev.tick()) {
                        tag.putDouble("legacy_step",prev.step());
                        tag.putDouble("legacy_ms",duration);
                        if (prev.remainder()>0) tag.putInt("anchor_round",prev.tail()==0 ? 1 : prev.extra());
                        if (prev.duration()>0) tag.putInt("legacy_length",tick(tag)-prev.tick());
                    }
                }
            }
            if (i==0) tag.remove("music_time");
            for (String key : List.of("mode","duration_ms","compensation_ticks","extra_tick","remainder_ms","_shift"))
                tag.remove(key);
            points.set(i,tag);
        }
    }

    /** 一次正向扫描。普通区间保留原刻距，锚点重新计算刻距，后续普通点继承位移。 */
    public static TimingGrid resolve(ListTag list, int offset) {
        if (list.isEmpty()) throw new IllegalArgumentException("缺少时间点");
        double actual = -offset;
        int old = 0, current = 0;
        for (int i=0;i<list.size();i++) {
            var b = list.getCompoundOrEmpty(i);
            int original = tick(b);
            if (i==0) {
                if (original!=0 || b.contains("music_time"))
                    throw new IllegalArgumentException("首点固定在第 0 刻，音频位置由谱面偏移决定");
            } else {
                var a = plain(list.getCompoundOrEmpty(i-1));
                int length = original-old;
                if (length<=0) throw new IllegalArgumentException("时间点必须按游戏刻严格递增");
                if (b.contains("music_time")) {
                    double end = b.getDoubleOr("music_time",Double.NaN);
                    int policy = b.getIntOr("compensation",-2);
                    if (policy < -2 || policy > 1000000) throw new IllegalArgumentException("补偿范围为 -2～1000000");
                    if (b.contains("legacy_ms") && (Math.abs(b.getDoubleOr("legacy_ms",0)-(end-actual))>1e-7
                            || b.getDoubleOr("legacy_step",0)!=a.step())) {
                        for (String key : List.of("legacy_ms","legacy_step","anchor_round","legacy_length")) b.remove(key);
                    }
                    var span = TimingGrid.fit(a,end-actual,policy,-1,b.getIntOr("anchor_round",-1));
                    length = b.getIntOr("legacy_length",span.ticks());
                    actual = end;
                } else actual += length*a.step();
                current = Math.addExact(current,length);
                b.putInt("time",current);
                list.set(i,b);
            }
            old = original;
        }
        return new TimingGrid(read(list,offset));
    }

    private static int offset(CompoundTag map) { return Math.max(0,map.getIntOr("music_offset",0)); }

    // 按草稿原来的刻位置确定插入顺序。预览和确认使用同一份求解逻辑。
    private static void preview(CompoundTag edit,ListTag points,int offset,boolean confirm) {
        var draft = edit.getCompoundOrEmpty("temp").copy();
        int ref = edit.getBooleanOr("is_new",false) ? -1 : edit.getIntOr("ref",-2);
        if (ref < -1 || ref >= points.size()) throw new IllegalArgumentException("时间点已失效");
        int time = tick(draft);
        if (time<0 || (ref==0 && time!=0)) throw new IllegalArgumentException("首点必须在第 0 刻");
        if (!(plain(draft).step()>0 && Double.isFinite(plain(draft).step())))
            throw new IllegalArgumentException("BPM 和每拍刻数必须为正");
        if (!draft.contains("music_time")) {
            draft.remove("compensation");
            draft.remove("anchor_round");
            draft.remove("legacy_length");
            draft.remove("legacy_step");
            draft.remove("legacy_ms");
        } else {
            draft.putDouble("music_time",draft.getDoubleOr("music_time",Double.NaN));
            draft.putInt("compensation",draft.getIntOr("compensation",-2));
            var prior = ref < 0 ? new CompoundTag() : points.getCompoundOrEmpty(ref);
            if (draft.getDoubleOr("music_time",0)!=prior.getDoubleOr("music_time",0)
                    || draft.getIntOr("compensation",-2)!=prior.getIntOr("compensation",-2)) {
                draft.remove("anchor_round");
                draft.remove("legacy_length");
                draft.remove("legacy_step");
                draft.remove("legacy_ms");
            }
        }
        var list = points.copy();
        if (ref>=0) list.remove(ref);
        int pos=0;
        while (pos<list.size() && tick(list.getCompoundOrEmpty(pos))<time) pos++;
        if (pos<list.size() && tick(list.getCompoundOrEmpty(pos))==time)
            throw new IllegalArgumentException("该刻已有时间点");
        list.add(pos,draft.copy());
        TimingGrid grid = resolve(list,offset);
        int resolved = tick(list.getCompoundOrEmpty(pos));
        double ms = grid.millis(resolved)-offset;
        edit.putDouble("abs_ms",ms);
        edit.putString("abs_text","%.3f ms · 第 %d 刻".formatted(ms,resolved));
        if (confirm) edit.put("temp",draft);
    }

    /** 数据包已处理常规 TPB 比例缩放。只修正锚点改变的边界，缩短时防止音符越过下一段。 */
    public static void shift(CompoundTag map,ListTag points,CompoundTag before,boolean scaleTime,boolean scaleEvents) {
        var original = points.copy();
        var grid = resolve(points,offset(map));
        var prior = before.getList("timing_points").orElseGet(ListTag::new);
        TimingGrid oldGrid = (scaleTime || scaleEvents) && !prior.isEmpty()
                ? new TimingGrid(read(prior,offset(before))) : null;
        java.util.function.IntUnaryOperator move = t -> {
            int lo=0,hi=original.size();
            while (lo+1<hi) {
                int mid=(lo+hi)>>>1;
                if (tick(original.getCompoundOrEmpty(mid))<=t) lo=mid;
                else hi=mid;
            }
            int value = Math.addExact(t,tick(points.getCompoundOrEmpty(lo))-tick(original.getCompoundOrEmpty(lo)));
            return hi==points.size() ? value : Math.min(value,tick(points.getCompoundOrEmpty(hi))-1);
        };
        java.util.function.IntUnaryOperator sync = t -> Math.toIntExact(Math.round(
                grid.tick(oldGrid.millis(t)-offset(before)+offset(map))));
        for (String key : List.of("notes","events")) {
            boolean scale = key.equals("notes") ? scaleTime : scaleEvents;
            var items=map.getList(key).orElseGet(ListTag::new);
            var priorItems=before.getList(key).orElseGet(ListTag::new);
            var eventTimes = new java.util.HashSet<Integer>();
            for (int i=0;i<items.size();i++) {
                var item=items.getCompoundOrEmpty(i);
                int value=scale && oldGrid!=null && items.size()==priorItems.size()
                        ? sync.applyAsInt(tick(priorItems.getCompoundOrEmpty(i))) : move.applyAsInt(tick(item));
                if (key.equals("events") && !eventTimes.add(value))
                    throw new IllegalArgumentException("调整后事件点重合，已取消本次修改，刻 " + value);
                item.putInt("time",value);
                items.set(i,item);
            }
            if (map.contains(key)) map.put(key,items);
        }
        if (map.contains("end_time")) map.putInt("end_time",scaleTime && oldGrid!=null && before.contains("end_time")
                ? sync.applyAsInt(before.getIntOr("end_time",0)) : move.applyAsInt(map.getIntOr("end_time",0)));
    }

    public static int run(CommandSourceStack source,String action) {
        var storage=source.getServer().getCommandStorage();
        var editor=storage.get(EDITOR);
        var history=editor.getList("history").orElseGet(ListTag::new);
        int cursor=editor.getIntOr("history_cursor",0);
        if (cursor<0 || cursor>=history.size()) return 0;
        var map=history.getCompoundOrEmpty(cursor);
        var points=map.getList("timing_points").orElseGet(ListTag::new);
        try {
            if (action.equals("abs") || action.equals("prepare")) {
                var edit=editor.getCompoundOrEmpty("editing");
                if (action.equals("abs") && edit.contains("anchor_delta")) {
                    var draft=edit.getCompoundOrEmpty("temp");
                    double base=draft.getDoubleOr("music_time",edit.getDoubleOr("abs_ms",Double.NaN));
                    if (Double.isFinite(base)) draft.putDouble("music_time",base+edit.getIntOr("anchor_delta",0));
                    edit.remove("anchor_delta");
                    edit.put("temp",draft);
                }
                edit.remove("abs_ms");
                edit.remove("abs_text");
                try { preview(edit,points,offset(map),action.equals("prepare")); }
                catch (IllegalArgumentException | ArithmeticException ex) {
                    if (action.equals("prepare")) throw ex;
                    edit.putString("abs_text","位置无效");
                }
                editor.put("editing",edit);
            } else {
                if (points.isEmpty()) return 1;
                if (action.equals("shift")) { map=map.copy(); points=points.copy(); }
                if (action.equals("migrate")) migrate(points,offset(map));
                else {
                    var before=storage.get(Identifier.parse("rhythm_axe:undo")).getCompoundOrEmpty("pre_snapshot");
                    shift(map,points,before,editor.getBooleanOr("sync_notes",false),editor.getBooleanOr("sync_events",false));
                }
                map.put("timing_points",points);
                history.set(cursor,map);
                editor.put("history",history);
            }
            storage.set(EDITOR,editor);
            return 1;
        } catch (IllegalArgumentException | ArithmeticException ex) {
            source.sendFailure(Component.literal("[时间点] "+ex.getMessage()));
            return 0;
        }
    }
}
