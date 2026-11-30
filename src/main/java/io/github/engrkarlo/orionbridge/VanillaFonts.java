package io.github.engrkarlo.orionbridge;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;
import java.util.zip.*;

/** Fetches only official version-matched client font assets, once, independently of rendering. */
final class VanillaFonts {
    private static final long MAX_CLIENT=96L*1024*1024;
    private static final Set<String> HOSTS=Set.of("piston-meta.mojang.com","piston-data.mojang.com","launchermeta.mojang.com","launcher.mojang.com");
    private final Path directory;
    private final String version;
    private final long deadline;
    VanillaFonts(Path directory,String version){this.directory=directory;this.version=version;deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(45);}
    Path cache(){return directory.resolve("vanilla-fonts-"+version.replaceAll("[^A-Za-z0-9._-]","_")+".zip");}
    private HttpURLConnection connect(String url)throws IOException{
        URI uri=URI.create(url);if(!"https".equals(uri.getScheme())||!HOSTS.contains(uri.getHost())||uri.getUserInfo()!=null||uri.getPort()!=-1||uri.getRawQuery()!=null||uri.getRawFragment()!=null)throw new IOException("unexpected asset origin");
        var conn=(HttpURLConnection)uri.toURL().openConnection();conn.setConnectTimeout(2500);conn.setReadTimeout(2500);conn.setInstanceFollowRedirects(false);
        if(conn.getResponseCode()!=200){conn.disconnect();throw new IOException("asset response unavailable");}return conn;
    }
    private void check()throws IOException{if(Thread.currentThread().isInterrupted()||System.nanoTime()>deadline)throw new IOException("asset deadline");}
    private JsonObject json(String url)throws IOException{
        var c=connect(url);try(InputStream in=c.getInputStream()){byte[] data=in.readNBytes(4*1024*1024+1);check();if(data.length>4*1024*1024)throw new IOException("manifest limit");return JsonParser.parseString(new String(data,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();}finally{c.disconnect();}
    }
    Path load()throws Exception{
        Path cache=cache();if(Files.isRegularFile(cache,LinkOption.NOFOLLOW_LINKS)&&Files.size(cache)<=RenderAssets.TOTAL_MAX){try(ZipFile z=new ZipFile(cache.toFile())){if(z.getEntry("assets/minecraft/font/default.json")!=null)return cache;}catch(IOException ignored){}}
        var manifest=json("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
        JsonObject match=null;for(JsonElement e:manifest.getAsJsonArray("versions")){JsonObject v=e.getAsJsonObject();if(version.equals(v.get("id").getAsString())){match=v;break;}}if(match==null)throw new IOException("no matching official client");
        JsonObject client=json(match.get("url").getAsString()).getAsJsonObject("downloads").getAsJsonObject("client");
        long size=client.get("size").getAsLong();String sha=client.get("sha1").getAsString();if(size<1||size>MAX_CLIENT||!sha.matches("[a-f0-9]{40}"))throw new IOException("client size");
        Files.createDirectories(directory);Path tmp=Files.createTempFile(directory,"client-fonts-",".tmp"),out=Files.createTempFile(directory,"font-cache-",".tmp");
        try{
            var digest=MessageDigest.getInstance("SHA-1");var c=connect(client.get("url").getAsString());
            try(InputStream in=c.getInputStream();OutputStream os=Files.newOutputStream(tmp)){
                byte[] buffer=new byte[32768];long received=0;for(int n;(n=in.read(buffer))!=-1;){check();received+=n;if(received>size)throw new IOException("client limit");digest.update(buffer,0,n);os.write(buffer,0,n);}if(received!=size)throw new IOException("client incomplete");
            }finally{c.disconnect();}
            if(!HexFormat.of().formatHex(digest.digest()).equals(sha))throw new IOException("client integrity");
            RenderAssets.Bytes bytes=new RenderAssets.Bytes();bytes.zip(tmp,true,Set.of());bytes.zip(tmp,false,bytes.referencedTextures());
            if(!bytes.data.containsKey("assets/minecraft/font/default.json"))throw new IOException("client fonts missing");
            try(var zip=new ZipOutputStream(Files.newOutputStream(out))){for(var e:bytes.data.entrySet()){check();zip.putNextEntry(new ZipEntry(e.getKey()));zip.write(e.getValue());zip.closeEntry();}}
            Files.move(out,cache,StandardCopyOption.REPLACE_EXISTING);return cache;
        }finally{Files.deleteIfExists(tmp);Files.deleteIfExists(out);}
    }
}
