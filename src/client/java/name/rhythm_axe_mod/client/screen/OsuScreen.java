package name.rhythm_axe_mod.client.screen;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.HashMap;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.gui.components.Tooltip;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import name.rhythm_axe_mod.client.OsuImport;
import name.rhythm_axe_mod.music.OsuFile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class OsuScreen extends Screen {
    private static final int FIELD_Y=94, TABLE_TOP=126, ROW_H=16, FOOTER=66;
    private static final int ACCENT=0xff65dfd0, MUTED=0xffa7b8ca, TEXT=0xfff1f5fa, GOLD=0xffffcf78;
    private static final String[] BASIC={"TPB 0自动","理想TPS","选档归一","补偿","容差ms"};
    private static final String[] SPEED={"下限","理想","上限","警戒","6惩罚"};
    private record Config(int tpb, OsuFile.Speed speed, boolean normalize, int compensation, double tolerance) {}
    private final Map<Integer,Map<Integer,Integer>> byDifficulty = new HashMap<>();
    private final Set<Integer> selected = new HashSet<>();
    private EditBox minBox,maxBox,warningBox,penaltyBox,batchBox;
    private Button normalButton,settingsButton;
    private boolean tuning;
    private int slot;
    private Map<Integer,Integer> edits() {
        return byDifficulty.computeIfAbsent(difficulty, ignored -> new HashMap<>());
    }

    private List<OsuFile> files = List.of();
    private EditBox path, id, tpbBox, tpsBox, compBox, tolBox;
    private boolean normalize = true;
    private boolean audio = true, busy;
    private int difficulty, page, x, w;
    private String status = "粘贴本地路径，或把文件拖入窗口";
    private String loaded = "";
    private OsuFile lastFile;
    private Config lastConfig;
    private OsuFile.Chart cachedChart;

    public OsuScreen() { super(Component.literal("导入 osu! 谱面")); }
    @Override public boolean isPauseScreen() { return false; }
    @Override public boolean shouldCloseOnEsc() { return !busy; }

    private EditBox edit(int left, int y, int size, String value) {
        EditBox box = new EditBox(font, left, y, size, 18, Component.empty());
        box.setMaxLength(1024);
        box.setValue(value);
        return addRenderableWidget(box);
    }

    private String text(EditBox box) {
        return box == null ? "" : box.getValue();
    }

    /** 参数输入框：短数字，长度限制 12。 */
    private EditBox field(int left, int y, int size, String value) {
        EditBox box = edit(left, y, size, value);
        box.setMaxLength(12);
        return box;
    }

    private Button button(int left, int y, int size, String label, Runnable click) {
        return addRenderableWidget(Button.builder(Component.literal(label), b -> {
            if (!busy) click.run();
        }).bounds(left, y, size, 18).build());
    }

    private EditBox parameter(EditBox old,int column,int initial,String hint) {
        var box=field(x+column*slot, FIELD_Y,slot-4, old==null ? Integer.toString(initial) : text(old));
        box.setTooltip(Tooltip.create(Component.literal(hint)));
        return box;
    }

    private void showSettings() {
        tpbBox.visible=normalButton.visible=compBox.visible=tolBox.visible=!tuning;
        minBox.visible=maxBox.visible=warningBox.visible=penaltyBox.visible=tuning;
        settingsButton.setMessage(Component.literal(tuning ? "返回参数" : "速度设置"));
        setFocused(null);
    }

    @Override protected void init() {
        w=Math.min(width-12,620);
        x=(width-w)/2;
        path=edit(x,16,w-52,text(path));
        button(x+w-48,16,48,"读取",this::open);
        button(x,38,42,"上个",()->select(-1));
        button(x+w-42,38,42,"下个",()->select(1));
        id=edit(x+18,60,w-92,text(id));
        addRenderableWidget(Button.builder(Component.literal(audio ? "音频：开" : "音频：关"), b->{
            if (!busy) { audio=!audio; b.setMessage(Component.literal(audio ? "音频：开" : "音频：关")); }
        }).bounds(x+w-70,60,70,18).build());
        slot=(w-56)/5;
        var defaults=OsuFile.Speed.DEFAULT;
        tpbBox=parameter(tpbBox,0,0,"0 逐段推荐，1～256 固定。行内修改优先。");
        tpsBox=parameter(tpsBox,1,defaults.ideal(),"推荐速度尽量接近此值。");
        normalButton=addRenderableWidget(Button.builder(Component.literal(normalize ? "开" : "关"), b->{
            if (!busy) { normalize=!normalize; b.setMessage(Component.literal(normalize ? "开" : "关")); }
        }).bounds(x+2*slot,FIELD_Y,slot-4,18).build());
        normalButton.setTooltip(Tooltip.create(Component.literal("仅选档时归一化，保留原始 BPM 和拍号。")));
        compBox=parameter(compBox,3,-2,"-2 自动，-1 均摊，0 单刻，正数指定补偿刻数。");
        tolBox=parameter(tolBox,4,2,"与源红线的误差不超过该值时自然接续。");
        minBox=parameter(minBox,0,defaults.min(),"舒适区下限，低于此值标黄。");
        maxBox=parameter(maxBox,2,defaults.max(),"舒适区上限，超过此值标黄。");
        warningBox=parameter(warningBox,3,defaults.warning(),"超过此值标红，自动选档最后考虑。");
        penaltyBox=parameter(penaltyBox,4,defaults.penalty(),"实际 6 TPB 的额外分数，越大越少选用。");
        settingsButton=button(x+5*slot,FIELD_Y,w-5*slot,"速度设置",()->{tuning=!tuning;showSettings();});
        showSettings();
        int y=height-FOOTER+2;
        button(x,y,46,"同BPM",this::expand).setTooltip(Tooltip.create(Component.literal("追加选中所有与所选行同 BPM 的段，包括其他页。")));
        button(x+48,y,36,"清选",selected::clear);
        batchBox=field(x+88,y,36,batchBox==null?"8":text(batchBox));
        batchBox.setTooltip(Tooltip.create(Component.literal("填写原拍 TPB（1～256），再点应用。")));
        button(x+126,y,40,"应用",()->{
            try {
                int value=intValue(batchBox,"批量 TPB");
                if (value<1 || value>256) throw new IllegalArgumentException("批量 TPB 范围 1～256");
                change(selected,value);
            } catch (IllegalArgumentException ex) {status=ex.getMessage();}
        });
        button(x+169,y,54,"恢复推荐",()->change(selected,0));
        button(x+226,y,Math.min(68,w-226),"清除覆盖",()->change(Set.of(),-1))
                .setTooltip(Tooltip.create(Component.literal("清除当前难度全部行内修改，重新按上方参数计算。")));
        button(x,height-23,38,"上页",()->page=Math.max(0,page-1));
        button(x+40,height-23,38,"下页",()->page++);
        button(x+w-126,height-23,74,"确认导入",this::save);
        button(x+w-50,height-23,50,"返回",this::onClose);
    }

    @Override public void onFilesDrop(List<Path> paths) {
        if (!busy && !paths.isEmpty()) { path.setValue(paths.getFirst().toString()); open(); }
    }

    private void select(int delta) {
        if (files.isEmpty()) return;
        selected.clear();
        difficulty = Math.floorMod(difficulty + delta, files.size());
        id.setValue(files.get(difficulty).id());
        page = 0;
        status = files.get(difficulty).artist() + " / " + files.get(difficulty).audio();
    }

    private void open() {
        String input = path.getValue().strip().replace("\"", "");
        path.setValue(input);
        files = List.of();
        byDifficulty.clear();
        selected.clear();
        lastFile=null;
        busy = true;
        status = "读取中…";
        CompletableFuture.supplyAsync(() -> {
            try { return OsuFile.open(Path.of(input)); }
            catch (Exception e) { throw new CompletionException(e); }
        }).whenCompleteAsync((list, error) -> {
            busy = false;
            if (error != null) { status = error.getCause().getMessage(); return; }
            files = list;
            loaded = input;
            difficulty = 0;
            select(0);
        }, Minecraft.getInstance());
    }

    private int intValue(EditBox box, String label) {
        try {
            return Integer.parseInt(text(box).strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " 需填写整数");
        }
    }

    private Config config() {
        var speed=new OsuFile.Speed(intValue(minBox,"下限"),intValue(tpsBox,"理想 TPS"),
                intValue(maxBox,"上限"),intValue(warningBox,"警戒"),intValue(penaltyBox,"6 TPB 惩罚"));
        double tolerance;
        try { tolerance=Double.parseDouble(text(tolBox).strip()); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("请填写容差毫秒数"); }
        return new Config(intValue(tpbBox,"TPB"),speed,normalize,intValue(compBox,"补偿"),tolerance);
    }

    private void expand() {
        if (selected.isEmpty()) {status="先点击表格行选段，再扩选同 BPM";return;}
        selected.addAll(files.get(difficulty).sameBpm(selected));
        status="已选 "+selected.size()+" 段（含其他页）";
    }

    // 在副本上完成整表求解后再替换，输入越界时保留最后一次可用的预览。
    private void change(Set<Integer> indices,int value) {
        if (files.isEmpty()) return;
        if (value>=0 && indices.isEmpty()) {status="请先点击要修改的表格行";return;}
        try {
            var cfg=config();
            var next=new HashMap<>(edits());
            if (value<0) next.clear();
            else for (int index : indices) {
                if (value==0 && cfg.tpb()==0) next.remove(index);
                else next.put(index,value);
            }
            var file=files.get(difficulty);
            var result=file.chart(cfg.tpb(),cfg.speed(),cfg.normalize(),cfg.compensation(),cfg.tolerance(),next);
            byDifficulty.put(difficulty,next);
            cachedChart=result;
            lastConfig=cfg;
            lastFile=file;
            status=value<0 ? "已清除当前难度的所有覆盖" : "已重算 "+indices.size()+" 段及后续时间轴";
        } catch (RuntimeException ex) {status=ex.getMessage();}
    }

    private OsuFile.Chart chart(OsuFile file) {
        Config cfg = config();
        if (file == lastFile && cfg.equals(lastConfig)) return cachedChart;
        cachedChart = file.chart(cfg.tpb(), cfg.speed(), cfg.normalize(), cfg.compensation(), cfg.tolerance(), edits());
        lastFile = file;
        lastConfig = cfg;
        return cachedChart;
    }

    private void save() {
        var mc = Minecraft.getInstance();
        var server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) { status = "导入仅支持本地单人世界"; return; }
        if (!mc.player.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_ADMIN)) {
            status = "只有管理员可以导入 osz 谱面"; return;
        }
        if (files.isEmpty() || !loaded.equals(path.getValue())) { status = "请先读取文件"; return; }
        var uuid = mc.player.getUUID();
        var file = files.get(difficulty);
        String name = id.getValue().strip();
        boolean sound = audio;
        try {
            var parsed = chart(file);
            busy = true;
            status = "正在导入，请稍候…";
            CompletableFuture.runAsync(() -> OsuImport.check(server, name), server)
                .thenApplyAsync(ignored -> {
                    try { return sound ? OsuImport.audio(mc.gameDirectory.toPath(), name, file) : 0; }
                    catch (Exception e) { throw new CompletionException(e); }
                }).thenAcceptAsync(length -> {
                    var player = server.getPlayerList().getPlayer(uuid);
                    if (player == null) throw new IllegalStateException("玩家已离开世界");
                    OsuImport.save(server, player, name, file, parsed, length, sound);
                }, server).whenCompleteAsync((ignored, error) -> {
                    busy = false;
                    if (error != null) { status = "导入失败 " + error.getCause().getMessage(); return; }
                    status = "已导入 " + name + "，请从谱面总表打开";
                    if (sound) mc.reloadResourcePacks();
                }, mc);
        } catch (Exception e) { status = e.getMessage(); }
    }

    private void line(GuiGraphicsExtractor g, String text, int left, int y, int size, int color) {
        g.text(font, font.plainSubstrByWidth(String.valueOf(text), size), left, y, color);
    }

    private void label(GuiGraphicsExtractor g, String text, int left, int y, int color) {
        g.text(font, text, left, y, color);
    }

    private int capacity() { return Math.max(1,(height-FOOTER-TABLE_TOP)/ROW_H-1); }
    private int tpbLeft() { return x+(w>=435 ? 200 : 157); }
    private static final int TPB_WIDTH=66;

    private int rowAt(double mx,double my) {
        int top=TABLE_TOP+ROW_H;
        if (mx<x || mx>=x+w || my<top || my>=top+capacity()*ROW_H) return -1;
        int index=page*capacity()+(int)((my-top)/ROW_H);
        return index<=files.get(difficulty).lines().size() ? index : -1;
    }

    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice) {
        if (super.mouseClicked(event,twice)) return true;
        if (busy || files.isEmpty() || event.button()!=0) return false;
        int index=rowAt(event.x(),event.y());
        if (index<0) return false;
        setFocused(null);
        try {
            var row=chart(files.get(difficulty)).segments().get(index);
            int local=(int)event.x()-tpbLeft();
            if (local>=0 && local<TPB_WIDTH) {
                int delta=local<19 ? -1 : local>=TPB_WIDTH-19 ? 1 : 0;
                int value=row.tpb()+delta;
                if (value<1 || value>256) status="TPB 范围 1～256";
                else change(Set.of(index),delta==0?0:value);
            } else if (!selected.add(index)) selected.remove(index);
        } catch (RuntimeException ex) {status=ex.getMessage();}
        return true;
    }

    @Override public boolean mouseScrolled(double mx,double my,double dx,double dy) {
        if (!busy && !files.isEmpty() && mx>=x && mx<x+w && my>=TABLE_TOP && my<height-FOOTER) {
            page=Math.clamp(page-(int)Math.signum(dy),0,files.get(difficulty).lines().size()/capacity());
            return true;
        }
        return super.mouseScrolled(mx,my,dx,dy);
    }

    private void table(GuiGraphicsExtractor g, List<OsuFile.Segment> rows, int mx,int my) {
        int size=capacity();
        int pages=(rows.size()+size-1)/size;
        page=Math.clamp(page,0,pages-1);
        int start=page*size, count=Math.min(size,rows.size()-start);
        int tp=tpbLeft();
        boolean wide=w>=435;
        int source=x+19, tick=x+(wide?100:74), bpm=x+(wide?147:112);
        int rate=tp+TPB_WIDTH+3, mode=rate+(wide?49:40);
        int actual=mode+36, bar=x+w-42;
        int hovered=rowAt(mx,my);
        int y=TABLE_TOP;
        g.fill(x,y,x+w,y+ROW_H,0xff24374a);
        label(g,"选",x+3,y+3,ACCENT);
        label(g,"源 ms",source,y+3,ACCENT);
        label(g,"刻",tick,y+3,ACCENT);
        label(g,"BPM",bpm,y+3,ACCENT);
        label(g,"TPB",tp+22,y+3,ACCENT);
        label(g,"TPS",rate,y+3,ACCENT);
        label(g,"定位",mode,y+3,ACCENT);
        if (wide) label(g,"实际 ms",actual,y+3,ACCENT);
        if (w>=490) label(g,"小节线",bar,y+3,ACCENT);
        var changes=edits();
        String hint=null;
        for (int i=0;i<count;i++) {
            int index=start+i;
            var row=rows.get(index);
            boolean on=selected.contains(index);
            y+=ROW_H;
            g.fill(x,y,x+w,y+ROW_H,on?0xff16484d:index==hovered?0xff243443:(i%2==0?0xff14202d:0xff1b2836));
            int ty=y+3;
            label(g,on?"[x]":"[ ]",x+1,ty,on?ACCENT:MUTED);
            line(g,index==0?"引子":(wide?"%.3f":"%.0f").formatted(row.red().ms()),source,ty,tick-source-2,TEXT);
            line(g,String.valueOf(row.tick()),tick,ty,bpm-tick-2,TEXT);
            line(g,"%.3f".formatted(60000/row.red().beat()),bpm,ty,tp-bpm-1,TEXT);
            boolean manual=changes.getOrDefault(index,0)>0;
            for (int side : new int[]{0,TPB_WIDTH-19}) {
                int bx=tp+side;
                g.fill(bx,y+1,bx+19,y+ROW_H-1,index==hovered && mx>=bx && mx<bx+19?0xff347575:0xff2b414f);
                label(g,side==0?"−":"+",bx+6,ty,ACCENT);
            }
            String value=String.valueOf(row.tpb());
            label(g,value,tp+(TPB_WIDTH-font.width(value))/2,ty,manual?GOLD:changes.containsKey(index)?0xffb5aaff:ACCENT);
            double tps=1000/row.point().step();
            int band=lastConfig.speed().band(tps);
            line(g,"%.2f".formatted(tps),rate,ty,mode-rate-1,band==2?0xffff7777:band==1?GOLD:TEXT);
            label(g,row.anchored()?"锚点":"接续",mode,ty,row.anchored()?ACCENT:MUTED);
            if (wide) line(g,"%.3f".formatted(row.actualMs()),actual,ty,(w>=490?bar:x+w)-actual-2,TEXT);
            if (w>=490) label(g,row.red().skip()?"跳过":"显示",bar,ty,row.red().skip()?MUTED:TEXT);
            if (index==hovered) {
                var p=row.point();
                String tail=p.duration()>0?"均摊":p.remainder()>0?"末尾 "+(p.tail()+p.extra())+" 刻补偿":"无补偿";
                hint=mx>=tp && mx<tp+TPB_WIDTH ? (manual?"手动":changes.containsKey(index)||lastConfig.tpb()==0?"自动":"固定")
                        +" · − / + 调整本段，点数字恢复推荐"
                        : "源 %.3f → 实际 %.3f ms · %s · %s".formatted(row.red().ms(),row.actualMs(),tail,
                                row.red().skip()?"跳过小节线":"显示小节线");
            }
        }
        line(g,"已选 "+selected.size()+" · "+(page+1)+"/"+pages+" 页",x+83,height-18,w-210,ACCENT);
        line(g,hint!=null?hint:"点行多选 · 金色 TPB 为手动 · 黄色 TPS 超出舒适区，红色超过警戒",x,115,w,MUTED);
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float dt) {
        g.fill(0,0,width,height,0xf00d1722);
        line(g,"导入 osu!   /   拖入 .osu 或 .osz 文件，或粘贴路径",x,3,w,ACCENT);
        label(g,"ID",x,65,MUTED);
        for (int i=0;i<5;i++) line(g,(tuning?SPEED:BASIC)[i],x+i*slot,82,slot-1,ACCENT);
        if (!files.isEmpty()) {
            var file=files.get(difficulty);
            line(g,(difficulty+1)+"/"+files.size()+"  ["+file.difficulty()+"] "+file.title(),x+46,43,w-92,TEXT);
            try {table(g,chart(file).segments(),mx,my);}
            catch (RuntimeException ex) {line(g,ex.getMessage(),x,TABLE_TOP+3,w,0xffff8888);}
        }
        super.extractRenderState(g,mx,my,dt);
        line(g,status,x,height-39,w,GOLD);
    }
}
