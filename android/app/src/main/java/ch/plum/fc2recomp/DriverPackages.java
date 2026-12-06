package ch.plum.fc2recomp;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.Build;
import org.json.JSONObject;
import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Secure importer for AdrenoTools/ADPKG driver archives. */
final class DriverPackages {
    static final class Driver {
        final String id, name, version, vendor, author, library;
        Driver(String id, JSONObject m) {
            this.id=id; name=m.optString("name","Custom Vulkan driver");
            version=m.optString("driverVersion",m.optString("packageVersion",""));
            vendor=m.optString("vendor",""); author=m.optString("author","");
            library=m.optString("libraryName","");
        }
        String label(){ return name + (version.isEmpty()?"":" · "+version) + (vendor.isEmpty()?"":" · "+vendor); }
    }
    static File root(File filesDir) { return new File(filesDir,"vulkan-drivers"); }
    static List<Driver> list(File filesDir) {
        ArrayList<Driver> out=new ArrayList<>();
        File[] dirs=root(filesDir).listFiles();
        if(dirs==null)return out;
        for(File d:dirs) if(d.isDirectory()) try {
            JSONObject m=readMeta(d);
            if(validMeta(m, Build.VERSION.SDK_INT) && validElf(new File(d,m.getString("libraryName"))))
                out.add(new Driver(d.getName(),m));
        } catch(Exception ignored) {}
        Collections.sort(out,(a,b)->a.label().compareToIgnoreCase(b.label()));
        return out;
    }
    static Driver selected(File filesDir,String id) {
        if(id==null||id.isEmpty())return null;
        for(Driver d:list(filesDir))if(d.id.equals(id))return d;
        return null;
    }
    static Driver importZip(ContentResolver resolver, Uri uri, File filesDir) throws Exception {
        File base=root(filesDir); if(!base.exists()&&!base.mkdirs())throw new IOException("Cannot create driver directory");
        File tmp=new File(base,".import-"+System.nanoTime()); if(!tmp.mkdirs())throw new IOException("Cannot create staging directory");
        long total=0; int entries=0; boolean ok=false;
        try(ZipInputStream zin=new ZipInputStream(resolver.openInputStream(uri))) {
            if(zin==null)throw new IOException("Cannot open ZIP");
            ZipEntry e; byte[] buf=new byte[65536];
            while((e=zin.getNextEntry())!=null) {
                if(++entries>512)throw new IOException("Too many ZIP entries");
                String n=e.getName().replace('\\','/');
                if(n.startsWith("/")||n.matches("^[A-Za-z]:.*"))throw new IOException("Unsafe ZIP path");
                String[] parts=n.split("/");
                for(String p:parts)if(p.equals("..")||p.equals("."))throw new IOException("Unsafe ZIP path");
                if(e.isDirectory()){zin.closeEntry();continue;}
                if(n.length()>240)throw new IOException("ZIP path too long");
                File out=new File(tmp,n);
                String canonical=out.getCanonicalPath(), rootPath=tmp.getCanonicalPath()+File.separator;
                if(!canonical.startsWith(rootPath))throw new IOException("ZIP path escapes destination");
                File parent=out.getParentFile();if(!parent.exists()&&!parent.mkdirs())throw new IOException("Cannot create directory");
                try(FileOutputStream fos=new FileOutputStream(out)){
                    int k;long fileBytes=0;
                    while((k=zin.read(buf))>0){fileBytes+=k;total+=k;if(fileBytes>256L*1024*1024||total>512L*1024*1024)throw new IOException("Driver archive is too large");fos.write(buf,0,k);}
                }
                zin.closeEntry();
            }
            JSONObject meta=readMeta(tmp);
            if(!validMeta(meta,Build.VERSION.SDK_INT))throw new IOException("Invalid or incompatible AdrenoTools meta.json");
            File lib=new File(tmp,meta.getString("libraryName"));
            if(!validElf(lib))throw new IOException("Driver library is not Android ARM64 ELF");
            String baseName=safeId(meta.optString("name","driver")+"-"+meta.optString("driverVersion",meta.optString("packageVersion","custom")));
            String id=baseName;int suffix=2;while(new File(base,id).exists())id=baseName+"-"+(suffix++);
            File dest=new File(base,id);
            if(!tmp.renameTo(dest))throw new IOException("Cannot install driver package");
            ok=true;return new Driver(id,meta);
        } finally { if(!ok)deleteTree(tmp); }
    }
    static JSONObject readMeta(File dir)throws Exception{
        File f=new File(dir,"meta.json");if(!f.isFile()||f.length()>65536)throw new IOException("meta.json missing or too large");
        byte[] b=new byte[(int)f.length()];try(FileInputStream in=new FileInputStream(f)){int p=0,k;while(p<b.length&&(k=in.read(b,p,b.length-p))>0)p+=k;if(p!=b.length)throw new IOException("Incomplete meta.json");}
        return new JSONObject(new String(b,java.nio.charset.StandardCharsets.UTF_8));
    }
    static boolean validMeta(JSONObject m,int api){
        String lib=m.optString("libraryName","");
        return m.optInt("schemaVersion",0)==1 && !m.optString("name","").trim().isEmpty()
                && !m.optString("author","").trim().isEmpty() && !m.optString("packageVersion","").trim().isEmpty()
                && (m.optString("vendor","").equals("Mesa")||m.optString("vendor","").equals("Qualcomm"))
                && !m.optString("driverVersion","").isEmpty() && m.optInt("minApi",0)<=api && m.optInt("minApi",0)>=23
                && lib.matches("[A-Za-z0-9_.+-]+\\.so");
    }
    static boolean validElf(File f){
        if(!f.isFile()||f.length()<64)return false;
        try(FileInputStream in=new FileInputStream(f)){byte[] h=new byte[20];if(in.read(h)!=20)return false;
            return h[0]==0x7f&&h[1]=='E'&&h[2]=='L'&&h[3]=='F'&&h[4]==2&&h[5]==1
                    &&(h[18]&255)==183&&(h[19]&255)==0;
        }catch(Exception e){return false;}
    }
    static boolean delete(File filesDir,String id){
        if(id==null||!id.matches("[A-Za-z0-9._-]{1,100}"))return false;
        File d=new File(root(filesDir),id);return d.isDirectory()&&deleteTree(d);
    }
    static String safeId(String s){
        String v=s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+","-").replaceAll("^-+|-+$","");
        if(v.isEmpty())v="custom-driver";return v.substring(0,Math.min(72,v.length()));
    }
    static boolean deleteTree(File f){
        File[] c=f.listFiles();if(c!=null)for(File x:c)deleteTree(x);
        return !f.exists()||f.delete();
    }
    private DriverPackages(){}
}
