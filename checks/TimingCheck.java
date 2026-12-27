import name.rhythm_axe_mod.music.TimingGrid;
import name.rhythm_axe_mod.music.OsuFile;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import name.rhythm_axe_mod.music.OsuFile.Speed;
import java.util.zip.*;

class TimingCheck {
    static void equal(double x, double y) {
        if (!(Math.abs(x - y) < 1e-6)) throw new AssertionError(x + " != " + y);
    }
    public static void main(String[] args) throws Exception {
        for (int y : new int[]{0,1}) {
            for (int z : new int[]{0,1,2,3,5,8}) {
                int extra = z == 0 ? 1 : y;
                int end = 8 + extra;
                var grid = new TimingGrid(List.of(new TimingGrid.Point(0,75,8,50,y,z,0),
                        TimingGrid.Point.plain(end,100,8)));
                equal(grid.mspt(end-1),(z * 100.0 + 50) / (z + extra));
                if (z < 8) equal(grid.mspt(7-z),100);
                equal(grid.millis(end),850);
                equal(grid.mspt(end),75);
                for (double t=0;t<12;t+=0.125) equal(grid.tick(grid.millis(t)),t);
            }
        }
        var legacy = new TimingGrid(List.of(TimingGrid.Point.plain(0,75,8),TimingGrid.Point.plain(8,100,8)));
        equal(legacy.millis(9),875);
        var free = new TimingGrid(List.of(new TimingGrid.Point(0,75,8,0,0,0,523),TimingGrid.Point.plain(10,100,8)));
        equal(free.mspt(0),52.3);
        for (int y : new int[]{0,1}) {
            var p = TimingGrid.Point.plain(0,246,4).split(13+y,808,3+y,false);
            equal(p.extra(),y);
            equal(p.tail(),3);
            var grid = new TimingGrid(List.of(p,TimingGrid.Point.plain(13+y,260,4)));
            equal(grid.millis(13+y),808);
            equal(grid.mspt(10),(3*p.step()+p.remainder())/(3+y));
        }
        for (int bpm : new int[]{70,106,110,175,260,290}) {
            var red = new OsuFile.Red(0,Math.nextUp(60000.0 / bpm),4,false);
            if (red.bpm()!=bpm) throw new AssertionError(red.bpm());
        }
        equal(new OsuFile.Red(0,60000.0/105.999,4,false).bpm(),105.999);
        var snap = new OsuFile(null,"","","","","","","",0,
                List.of(new OsuFile.Red(400,400,4,false),new OsuFile.Red(1401,400,4,false),
                        new OsuFile.Red(2402,400,4,false),new OsuFile.Red(3403,400,4,false)));
        var snapped=snap.chart(8,new Speed(1,20,1000,1000,0),true,-2,2,Map.of()).segments();
        equal(snapped.get(2).actualMs(),1400);
        equal(snapped.get(3).actualMs(),2400);
        equal(snapped.get(4).actualMs(),3403);
        if (snapped.get(3).anchored() || !snapped.get(4).anchored()) throw new AssertionError();
        for (int delta : new int[]{-3,-2,-1,0,1,2,3}) {
            var span=TimingGrid.fit(TimingGrid.Point.plain(0,150,8),1000+delta,-2,2,-1);
            if (span.anchored() != (Math.abs(delta)>2)) throw new AssertionError();
        }
        var varying = new OsuFile(null,"","","","","","","",0,
                List.of(new OsuFile.Red(0,60000.0/70,4,false),new OsuFile.Red(3000,60000.0/110,4,false),
                        new OsuFile.Red(6000,500,4,false),new OsuFile.Red(9000,250.000000000001,4,false),
                        new OsuFile.Red(12000,60000.0/180,4,false)));
        var auto = varying.chart(0,new Speed(1,20,1000,1000,0),true,-2,2,Map.of());
        int[] expected = {16,16,12,12,6,6};
        for (int i=0;i<expected.length;i++) equal(auto.segments().get(i).tpb(),expected[i]);
        equal(varying.chart(0,new Speed(1,30,1000,1000,0),true,-2,2,Map.of()).segments().get(1).tpb(),24);
        equal(varying.chart(0,new Speed(1,22,1000,1000,0),true,-2,2,Map.of()).segments().getLast().tpb(),8);
        equal(auto.offset(),858);
        for (int i=0;i<varying.lines().size();i++)
            if (!varying.lines().get(i).equals(auto.segments().get(i+1).red())) throw new AssertionError("source red changed");
        var odd = new OsuFile(null,"","","","","","","",0,List.of(new OsuFile.Red(0,200,3,true)));
        equal(odd.chart(0,new Speed(1,20,1000,1000,0),true,-2,2,Map.of()).segments().getLast().tpb(),4);
        equal(odd.chart(0,new Speed(1,20,1000,1000,0),true,-2,2,Map.of()).segments().getLast().red().meter(),3);
        equal(varying.chart(0,new Speed(1,20,1000,1000,0),false,-2,2,Map.of()).segments().get(1).tpb(),12);
        for (var row : varying.chart(9,new Speed(1,20,1000,1000,0),true,-2,2,Map.of()).segments()) equal(row.tpb(),9);
        try {new Speed(25,24,32,40,4); throw new AssertionError();} catch (IllegalArgumentException expectedError) {}
        try {varying.chart(0,Speed.DEFAULT,true,-2,2,Map.of(3,257)); throw new AssertionError();}
        catch (IllegalArgumentException expectedError) {}
        var speed=Speed.DEFAULT;
        equal(speed.band(18),0);
        equal(speed.band(32),0);
        equal(speed.band(17.9),1);
        equal(speed.band(40),1);
        equal(speed.band(40.1),2);
        equal(speed.recommend(60000.0/180,true),8);
        equal(speed.recommend(60000.0/110,true),12);
        equal(new Speed(18,20,32,40,0).recommend(60000.0/180,true),6);
        equal(new Speed(18,20,32,40,4).recommend(60000.0/180,true),8);
        equal(new Speed(18,20,23,40,4).recommend(60000.0/180,true),6);
        equal(new Speed(18,24,32,40,0).recommend(60000.0/150,true),8);
        if (!varying.sameBpm(Set.of(1,3)).equals(Set.of(0,1,3))) throw new AssertionError();
        var changed=varying.chart(0,speed,true,-2,2,Map.of(1,16,3,9));
        var baseline=varying.chart(0,speed,true,-2,2,Map.of());
        equal(changed.segments().get(1).tpb(),16);
        equal(changed.segments().get(3).tpb(),9);
        if (changed.segments().get(2).tick()==baseline.segments().get(2).tick()) throw new AssertionError();
        for (var row : changed.segments()) {
            equal(changed.grid().millis(row.tick())-changed.offset(),row.actualMs());
            if (Math.abs(row.actualMs()-row.red().ms())>2.00001) throw new AssertionError();
        }
        equal(varying.chart(9,speed,true,-2,2,Map.of(5,0)).segments().getLast().tpb(),8);
        var reset=varying.chart(0,speed,true,-2,2,Map.of());
        if (!reset.segments().equals(baseline.segments())) throw new AssertionError();
        var chain = new OsuFile(null,"","","","","","","",0,List.of(
                new OsuFile.Red(0,400,4,false),new OsuFile.Red(600,400,4,false),new OsuFile.Red(1200,400,4,false)));
        var regular=chain.chart(8,speed,true,-2,2,Map.of());
        var irregular=chain.chart(8,speed,true,-2,2,Map.of(1,7));
        if (regular.segments().get(2).anchored() || !irregular.segments().get(2).anchored() ||
                irregular.segments().get(1).point().tail()!=4) throw new AssertionError();
        equal(irregular.grid().millis(irregular.segments().get(2).tick())-irregular.offset(),600);
        System.out.println("OK: comfort, penalty, warning, group edit, anchor and compensation changes");
        int[] ms = {59,916,17415,59776,60299,60899,61465,62435,66080,66496,66808,67058,
                67433,67947,68238,68488,68694,68954,69762,72356,77409};
        int[] bpm = {70,70,70,96,100,106,110,96,96,96,120,160,175,206,240,290,230,246,260,75,180};
        String text = "[Metadata]\nTitle:A B!\nTitleUnicode:测试\nVersion:Hard\n[TimingPoints]\n10,-50,4,0,0,100,0,8\n";
        for (int i=0;i<ms.length;i++) text+=ms[i]+","+60000.0/bpm[i]+",4,0,0,100,1,"+(i==2?9:0)+"\n";
        var osu = Files.createTempFile("test",".osu");
        var osz = Files.createTempFile("test",".osz");
        try {
            Files.writeString(osu,text);
            try (var zip = new ZipOutputStream(Files.newOutputStream(osz))) {
                for (String diff : List.of("Hard","Easy")) {
                    zip.putNextEntry(new ZipEntry("folder/"+diff+".osu"));
                    zip.write(text.replace("Hard",diff).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            equal(OsuFile.open(osz).size(),2);
            for (var path : List.of(osz,osu)) {
                var file = OsuFile.open(path).getFirst();
                if (!file.id().equals("a_b") || !file.lines().get(2).skip() || !file.title().equals("测试"))
                    throw new AssertionError();
                for (int c : new int[]{-2,-1,0,3,9}) {
                    var chart = file.chart(12,new Speed(1,20,1000,1000,0),true,c,0,Map.of());
                    equal(chart.segments().size(),ms.length+1);
                    for (int i=0;i<ms.length;i++) {
                        int tick=chart.segments().get(i+1).tick();
                        equal(chart.grid().millis(tick)-chart.offset(),ms[i]);
                        equal(chart.grid().tick(ms[i]+chart.offset()),tick);
                    }
                }
            }
        } finally {
            Files.deleteIfExists(osu);
            Files.deleteIfExists(osz);
        }
        System.out.println("OK: 850ms tails, legacy, free, osu/osz, 21 anchors and inverse");
    }
}
