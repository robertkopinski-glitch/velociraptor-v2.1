package hu.velociraptor.usbprobe;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONArray;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Offline-v3.4 road matching port, for manually supplied test positions only. */
final class OfflineReplay {
    static final class Result {
        final int limit;
        final String roadName, roadClass, source, status, schema;
        final double score;
        final String category, area, carriageway, conditions, provider, areaSource;
        Result(int limit, String name, String roadClass, String source, String status, String schema, double score) {
            this(limit,name,roadClass,source,status,schema,score,"[nincs találat]","[nincs találat]","[nincs találat]","[nincs találat]","[nincs találat]","[nincs találat]");
        }
        Result(int limit, String name, String roadClass, String source, String status, String schema, double score,
               String category, String area, String carriageway, String conditions, String provider, String areaSource) {
            this.areaSource=areaSource;
            this.category=category;this.area=area;this.carriageway=carriageway;this.conditions=conditions;this.provider=provider;
            this.limit=limit; this.roadName=name; this.roadClass=roadClass; this.source=source;
            this.status=status;this.schema=schema;this.score=score;
        }
        // Diagnostic taxonomy only; never vehicle wire codes.
        int roadKind() {
            switch(category.trim().toLowerCase(Locale.ROOT)) {
                case "1": case "motorway": return 2;
                case "2": return 3;
                case "trunk": return 4;
                case "8": return 5;
                case "9": return 6;
                case "p": return 7;
                case "3":case "4":case "5":case "6":case "7":
                case "primary":case "secondary":case "tertiary":case "residential":
                case "service":case "unclassified":case "living_street":return 1;
                default:return 0;
            }
        }
        String roadKindLabel(){
            return new String[]{"Ismeretlen","Normál út","Autópálya-kategória","Autóút (KUTKA)","Trunk (térképi főút; jogi státusz nem igazolt)","Gyorsforgalmi csomóponti ág","Egyéb csomóponti ág","Pihenő út"}[roadKind()];
        }
        int areaKind(){
            if(!area.equals("urban") && !area.equals("rural"))return 0;
            boolean original=areaSource.equals("V35_ORIGINAL");
            if(original)return area.equals("urban")?1:2;
            if(areaSource.equals("POLYGON_INSIDE_ESTIMATE") && area.equals("urban"))return 3;
            if(areaSource.equals("POLYGON_OUTSIDE_ESTIMATE") && area.equals("rural"))return 4;
            return area.equals("urban")?5:6;
        }
        String areaKindLabel(){
            return new String[]{"Ismeretlen","Belterület – eredeti DB","Külterület – eredeti DB","Belterület – poligonbecslés","Külterület – poligonbecslés","Belterület – eredete nem azonosított","Külterület – eredete nem azonosított"}[areaKind()];
        }
        int sourceCategory() {
            if(limit<=0)return 0;
            return source.equals("default") || source.startsWith("KRESZ_") || source.startsWith("ESTIMATE_") || source.isEmpty() ? 2 : 1;
        }
    }
    private static String safe(Cursor c,int i){return c.isNull(i)?"":c.getString(i);}
    private static String raw(Cursor c,int i){
        if(c.isNull(i))return "[NULL]";
        if(c.getType(i)==Cursor.FIELD_TYPE_BLOB)return "[BLOB: "+c.getBlob(i).length+" bájt]";
        String s=c.getString(i);
        return s.isEmpty()?"[üres]":s;
    }
    static String validate(File file) {
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY)) {
            StringBuilder schema=new StringBuilder();
            try(Cursor c=db.rawQuery("PRAGMA table_info(segments)",null)){
                while(c.moveToNext()){if(schema.length()!=0)schema.append(", ");schema.append(c.getString(1));}
            }
            try(Cursor c=db.rawQuery("SELECT s.name,s.road,s.geometry,s.direction,s.forward_limit,s.backward_limit,s.forward_source,s.backward_source,s.category,s.area,s.carriageway,s.conditions,s.provider FROM spatial r JOIN segments s ON s.id=r.id LIMIT 1",null)){
                if(!c.moveToFirst())throw new IllegalArgumentException("Üres segments/spatial adatbázis");
            }
            return schema.toString();
        }
    }
    static Result lookup(File file,double lat,double lon,double direction) throws Exception {
        if(!Double.isFinite(lat)||!Double.isFinite(lon)||!Double.isFinite(direction)||Math.abs(lat)>=89.0||Math.abs(lon)>180)
            throw new IllegalArgumentException("Érvénytelen próbapozíció");
        double bearing=((direction%360)+360)%360, sy=111195.0,sx=sy*Math.cos(Math.toRadians(lat)),radius=30;
        List<Result> candidates=new ArrayList<>();
        String schema=validate(file);
        String areaSourceExpr=java.util.Arrays.asList(schema.split(", ")).contains("area_source")?"s.area_source":"NULL";
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(file.getAbsolutePath(),null,SQLiteDatabase.OPEN_READONLY);
            Cursor c=db.rawQuery("SELECT s.name,s.road,s.geometry,s.direction,s.forward_limit,s.backward_limit,s.forward_source,s.backward_source,s.category,s.area,s.carriageway,s.conditions,s.provider, "+areaSourceExpr+" FROM spatial r JOIN segments s ON s.id=r.id WHERE r.min_lon <= ? AND r.max_lon >= ? AND r.min_lat <= ? AND r.max_lat >= ?",
                new String[]{Double.toString(lon+radius/sx),Double.toString(lon-radius/sx),Double.toString(lat+radius/sy),Double.toString(lat-radius/sy)})) {
            while(c.moveToNext()) {
                JSONArray geometry=new JSONArray(c.getString(2));
                double dist=Double.POSITIVE_INFINITY, head=0;
                for(int i=0;i<geometry.length()-1;i++) {
                    JSONArray a=geometry.getJSONArray(i),b=geometry.getJSONArray(i+1);
                    double x=(a.getDouble(0)-lon)*sx,y=(a.getDouble(1)-lat)*sy;
                    double dx=(b.getDouble(0)-a.getDouble(0))*sx,dy=(b.getDouble(1)-a.getDouble(1))*sy;
                    double q=dx*dx+dy*dy;if(q==0)continue;
                    double t=Math.min(1,Math.max(0,-(x*dx+y*dy)/q));
                    double d=Math.hypot(x+t*dx,y+t*dy);
                    if(d<dist){dist=d;head=(Math.toDegrees(Math.atan2(dx,dy))+360)%360;}
                }
                if(dist>radius)continue;
                double delta=Math.abs((bearing-head+540)%360-180),angle=Math.min(delta,180-delta);
                if(angle>65)continue;
                boolean forward=delta<=90;
                int dir=c.getInt(3);
                if(dir!=0&&(forward?1:-1)!=dir)continue;
                int index=forward?4:5;
                int limit=c.isNull(index)?-1:c.getInt(index);
                String road=safe(c,1),name=safe(c,0);
                if(name.trim().isEmpty())name=road;
                candidates.add(new Result(limit,name,road,safe(c,forward?6:7),"Offline találat",schema,dist+angle*0.25,raw(c,8),raw(c,9),raw(c,10),raw(c,11),raw(c,12),raw(c,13)));
            }
        }
        candidates.sort(Comparator.comparingDouble(a->a.score));
        if(candidates.isEmpty())return new Result(-1,"","","","Nincs illeszkedő út",schema,0);
        Result best=candidates.get(0);
        for(int i=1;i<candidates.size();i++){
            Result x=candidates.get(i);
            if(x.score-best.score<5&&x.limit!=best.limit)return new Result(-1,"","","","Bizonytalan útillesztés",schema,0);
        }
        return best;
    }
}
