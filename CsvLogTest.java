package hu.velociraptor.gpslogger;
import java.io.*;
import java.nio.file.*;
import java.util.Locale;
public class CsvLogTest {
 public static void main(String[] args)throws Exception{
  Locale.setDefault(Locale.GERMANY);
  if(!CsvLog.cell(1.25).equals("1.25000000"))throw new AssertionError("decimal");
  if(!CsvLog.cell("a,b\"c").equals("\"a,b\"\"c\""))throw new AssertionError("escape");
  if(!CsvLog.cell(Double.NaN).equals(""))throw new AssertionError("NaN");
  Object[] row=new Object[24];row[0]="FIX";row[7]=47.12345678;row[8]=19.12345678;
  File f=File.createTempFile("gpscsv", ".csv");
  try(CsvLog csv=new CsvLog(f)){csv.row(row);}
  String s=new String(Files.readAllBytes(f.toPath()),java.nio.charset.StandardCharsets.UTF_8);
  if(!s.startsWith(CsvLog.HEADER)||!s.contains("47.12345678,19.12345678"))throw new AssertionError(s);
  if(s.split("\n")[1].split(",",-1).length!=24)throw new AssertionError("columns");
  f.delete();System.out.println("CSV test passed");
 }
}
