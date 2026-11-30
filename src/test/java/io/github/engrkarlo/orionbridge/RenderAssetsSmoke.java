package io.github.engrkarlo.orionbridge;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import javax.imageio.ImageIO;
public final class RenderAssetsSmoke {
 public static void main(String[] args)throws Exception{
  if(RenderAssets.asset("assets/minecraft/textures/../../bad.png"))throw new AssertionError("unsafe path");
  var image=new BufferedImage(8,8,BufferedImage.TYPE_INT_ARGB);image.setRGB(0,0,0xffffffff);var out=new ByteArrayOutputStream();ImageIO.write(image,"PNG",out);
  var bytes=new RenderAssets.Bytes();bytes.put("assets/minecraft/textures/font/rank.png",out.toByteArray());bytes.put("assets/minecraft/font/default.json","{\"providers\":[{\"type\":\"bitmap\",\"file\":\"minecraft:font/rank.png\",\"height\":8,\"ascent\":7,\"chars\":[\"\\ue001\"]}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
  bytes.put("assets/test/font/ranks.json","{\"providers\":[{\"type\":\"reference\",\"id\":\"minecraft:default\"},{\"type\":\"space\",\"advances\":{\" \":4}}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
  var a=RenderAssets.build(bytes.data);if(a.glyph("test:ranks",0xe001)==null||a.glyph("test:ranks",32).advance()!=4)throw new AssertionError("reference or space missing");if(a.glyph("minecraft:default",0xe001)==null)throw new AssertionError("glyph missing");
  bytes.layer("assets/minecraft/font/default.json","{\"providers\":[{\"type\":\"space\",\"advances\":{\" \":3}}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
  var layered=RenderAssets.build(bytes.data);if(layered.glyph("minecraft:default",0xe001)==null||layered.glyph("minecraft:default",32).advance()!=3)throw new AssertionError("font layer lost");
  if(RenderAssets.png(new byte[8],1024)!=null)throw new AssertionError("invalid png");
 }
}
