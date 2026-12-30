package hu.velociraptor.gpslogger;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class CsvLog implements Closeable {
    static final String HEADER="event,session,received_utc_ms,received_elapsed_ns,fix_utc_ms,fix_elapsed_ns,fix_age_ms,latitude,longitude,horizontal_accuracy_m,speed_mps,bearing_deg,speed_accuracy_mps,bearing_accuracy_deg,altitude_m,vertical_accuracy_m,provider,is_mock,sat_visible,sat_used,sat_status_elapsed_ns,sat_status_age_ms,cn0_mean_dbhz,note";
    private final FileOutputStream stream;
    private final BufferedWriter writer;
    CsvLog(File path) throws IOException {
        stream=new FileOutputStream(path,false);
        writer=new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8));
        writer.write(HEADER); writer.newLine(); writer.flush(); stream.getFD().sync();
    }
    static String cell(Object value){
        if(value==null) return "";
        String s;
        if(value instanceof Float || value instanceof Double){
            double x=((Number)value).doubleValue();
            if(Double.isNaN(x)||Double.isInfinite(x)) return "";
            s=String.format(Locale.US,"%.8f",x);
        } else s=value.toString();
        if(s.contains(",")||s.contains("\"")||s.contains("\n")||s.contains("\r")) return "\""+s.replace("\"","\"\"")+"\"";
        return s;
    }
    static String line(Object... values){
        if(values.length!=24) throw new IllegalArgumentException("Expected 24 columns, got "+values.length);
        StringBuilder b=new StringBuilder();
        for(int i=0;i<values.length;i++){if(i>0)b.append(',');b.append(cell(values[i]));}
        return b.toString();
    }
    void row(Object... values)throws IOException{writer.write(line(values));writer.newLine();writer.flush();}
    void sync()throws IOException{writer.flush();stream.getFD().sync();}
    public void close()throws IOException{try{sync();}finally{writer.close();}}
}
