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
  var logo=new BufferedImage(229,128,BufferedImage.TYPE_INT_ARGB);logo.setRGB(200,80,0xffffffff);var png=new ByteArrayOutputStream();ImageIO.write(logo,"PNG",png);
  bytes.put("assets/minecraft/textures/font/logo.png",png.toByteArray());
  bytes.layer("assets/minecraft/font/default.json","{\"providers\":[{\"type\":\"bitmap\",\"file\":\"minecraft:font/logo.png\",\"height\":90,\"ascent\":20,\"chars\":[\"\\ue010\"]}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
  var large=RenderAssets.build(bytes.data);var glyph=large.glyph("minecraft:default",0xe010);if(glyph==null||glyph.height()!=90||glyph.ascent()!=20||glyph.width()!=161)throw new AssertionError("large glyph lost");
  var graphics=new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB).createGraphics();graphics.setFont(new java.awt.Font(java.awt.Font.MONOSPACED,0,16));
  var lines=List.of(List.of(new OrionRender.Span("\ue010",RenderAssets.DEFAULT,0xffffff)),List.<OrionRender.Span>of());
  var section=OrionRender.sectionBounds(large,graphics.getFontMetrics(),lines);graphics.dispose();
  if(section.top()>-26||section.bottom()<156||section.width()<322)throw new AssertionError("header cropped "+section);
  var spans=new ArrayList<OrionRender.Span>();OrionRender.legacySpans("§cA§rB","oraxen:ranks",0xffffff,spans);
  if(spans.size()!=2||!spans.get(0).text().equals("A")||spans.get(0).rgb()!=0xff5555||spans.get(1).rgb()!=0xffffff||!spans.get(1).font().equals("oraxen:ranks")||!spans.get(1).text().equals("B"))throw new AssertionError("legacy reset");
  if(RenderAssets.png(new byte[8],1024)!=null)throw new AssertionError("invalid png");
 }
}
