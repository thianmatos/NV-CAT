package com.christian.nvcat;
import java.text.SimpleDateFormat;import java.util.Date;import java.util.Locale;
public class DiagLog{private static final StringBuilder B=new StringBuilder();
public static synchronized void log(String s){B.append(new SimpleDateFormat("HH:mm:ss",Locale.US).format(new Date())).append("  ").append(s).append("\n");if(B.length()>200000)B.delete(0,B.length()-200000);}
public static synchronized String all(){return B.toString();}
public static synchronized void clear(){B.setLength(0);}}
