package com.cfty.tv.modules;
import android.content.Context;
import org.json.JSONArray;import org.json.JSONObject;
import java.io.*;import java.nio.charset.StandardCharsets;import java.util.*;
/** 第九十七刀：模块注册表，已装索引/指纹/启停/数据目录，存应用私有目录。 */
final class ModuleRegistry {
    static final class Item {
        String id,name,version,kind,entry,desktopRoute,signer,digest;int versionCode;boolean enabled=true;
        JSONObject toJson()throws Exception{JSONObject o=new JSONObject();o.put("id",id);o.put("name",name);o.put("version",version);o.put("versionCode",versionCode);o.put("kind",kind);o.put("entry",entry);o.put("desktopRoute",desktopRoute);o.put("signer",signer);o.put("digest",digest);o.put("enabled",enabled);return o;}
        static Item from(JSONObject o){Item i=new Item();i.id=o.optString("id");i.name=o.optString("name");i.version=o.optString("version");i.versionCode=o.optInt("versionCode");i.kind=o.optString("kind");i.entry=o.optString("entry");i.desktopRoute=o.optString("desktopRoute");i.signer=o.optString("signer");i.digest=o.optString("digest");i.enabled=o.optBoolean("enabled",true);return i;}
    }
    private final File dir,file;private final List<Item> items=new ArrayList<>();
    ModuleRegistry(Context c){dir=new File(c.getFilesDir(),"modules");dir.mkdirs();file=new File(dir,"registry.json");load();}
    File dir(){return dir;}
    File moduleDir(String id){File f=new File(dir,id);f.mkdirs();return f;}
    File archive(Item i){return new File(moduleDir(i.id),i.digest+".vpm");}
    File root(Item i){return new File(moduleDir(i.id),"root-"+i.digest);}
    File data(String id){File f=new File(moduleDir(id),"data");f.mkdirs();return f;}
    List<Item> items(){return items;}
    Item find(String id){for(Item i:items)if(i.id.equals(id))return i;return null;}
    private void load(){try{if(!file.isFile())return;JSONArray a=new JSONArray(new String(read(file),StandardCharsets.UTF_8));for(int k=0;k<a.length();k++)items.add(Item.from(a.getJSONObject(k)));}catch(Exception ignored){}}
    void save(){try{JSONArray a=new JSONArray();for(Item i:items)a.put(i.toJson());File tmp=new File(dir,"registry.tmp");try(FileOutputStream o=new FileOutputStream(tmp)){o.write(a.toString().getBytes(StandardCharsets.UTF_8));}if(!tmp.renameTo(file)){try(FileOutputStream o=new FileOutputStream(file)){o.write(a.toString().getBytes(StandardCharsets.UTF_8));}tmp.delete();}}catch(Exception ignored){}}
    void put(Item i){Item old=find(i.id);if(old!=null)items.remove(old);items.add(i);save();}
    void remove(Item i){items.remove(i);save();delete(moduleDir(i.id));}
    static byte[] read(File f)throws Exception{try(FileInputStream in=new FileInputStream(f);ByteArrayOutputStream o=new ByteArrayOutputStream()){byte[]b=new byte[8192];for(int n;(n=in.read(b))>=0;)o.write(b,0,n);return o.toByteArray();}}
    static void delete(File f){if(f.isDirectory()){File[]c=f.listFiles();if(c!=null)for(File x:c)delete(x);}f.setWritable(true);f.delete();}
}
