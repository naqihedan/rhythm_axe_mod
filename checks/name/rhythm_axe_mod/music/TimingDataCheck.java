package name.rhythm_axe_mod.music;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

class TimingDataCheck {
    static CompoundTag at(int time) {
        var p = new CompoundTag();
        p.putInt("time", time);
        p.putDouble("bpm", 246);
        p.putInt("tpb", 4);
        return p;
    }

    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        var map = new CompoundTag();
        var list = new ListTag();
        var first = at(0);
        first.putDouble("music_time", -799);
        first.putInt("compensation_ticks", 3);
        var second = at(13);
        second.putDouble("music_time",9);
        list.add(first);
        list.add(second);
        list.add(at(44));
        var converted = TimingData.read(list,799);
        check(Math.abs(new TimingGrid(converted).millis(13)-808)<1e-7);
        TimingData.migrate(list,799);
        check(!first.contains("music_time"));
        check(Math.abs(TimingData.resolve(list,799).millis(13)-808)<1e-7);
        var a=at(0);
        a.putDouble("bpm",150);
        a.putInt("tpb",8);
        a.putDouble("remainder_ms",20);
        a.putInt("compensation_ticks",4);
        list.clear();
        list.add(a);
        list.add(at(20));
        list.add(at(44));
        TimingData.migrate(list,0);
        check(list.getCompoundOrEmpty(1).getDoubleOr("music_time",0)==1020);
        var before=list.copy();
        var c=at(10);
        c.putDouble("bpm",150);
        c.putInt("tpb",10);
        list.add(1,c);
        for(String key : new String[]{"notes","events"}) {
            var items=new ListTag();
            for(int t : new int[]{10,20,50}) items.add(at(t));
            map.put(key,items);
        }
        map.putInt("end_time",60);
        TimingData.shift(map,list,new CompoundTag(),false,false);
        check(list.getCompoundOrEmpty(2).getIntOr("time",0)==23);
        check(list.getCompoundOrEmpty(3).getIntOr("time",0)==47);
        check(map.getIntOr("end_time",0)==63);
        check(TimingData.resolve(list,0).millis(23)==1020);
        list.remove(1);
        TimingData.shift(map,list,new CompoundTag(),false,false);
        check(before.equals(list));
        check(map.getIntOr("end_time",0)==60);
        for(String key : new String[]{"notes","events"})
            check(map.getList(key).orElseThrow().getCompoundOrEmpty(1).getIntOr("time",0)==20);
        var old=map.copy();
        old.put("timing_points",list.copy());
        list.getCompoundOrEmpty(0).putInt("tpb",16);
        TimingData.shift(map,list,old,true,true);
        check(list.getCompoundOrEmpty(1).getIntOr("time",0)==41);
        check(map.getList("notes").orElseThrow().getCompoundOrEmpty(1).getIntOr("time",0)==41);
        var pinned=list.getCompoundOrEmpty(1);
        pinned.putDouble("music_time",1001);
        check(Math.abs(TimingData.resolve(list,0).millis(40)-1001)<1e-7);
        check(pinned.contains("music_time"));
        var legacy=new ListTag();
        var free=at(0);
        free.putString("mode","free");
        free.putDouble("duration_ms",523);
        legacy.add(free);
        legacy.add(at(10));
        TimingData.migrate(legacy,0);
        check(TimingData.resolve(legacy,0).millis(10)==523);
        check(legacy.getCompoundOrEmpty(1).getIntOr("time",0)==10);
        System.out.println("OK: migration, insert, delete, rescale with absolute boundary");
    }
}
