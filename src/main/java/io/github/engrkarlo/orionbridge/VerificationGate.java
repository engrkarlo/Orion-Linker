package io.github.engrkarlo.orionbridge;

import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.configuration.file.YamlConfiguration;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;

final class VerificationGate implements Listener,AutoCloseable {
    private final OrionBridge plugin;
    private final VerificationState state;
    VerificationState reloadState(){return state.forReload(System.currentTimeMillis());}
    private final AuthenticatedIdentity identities;
    private VerificationMenus menus;
    void replaceMenus(VerificationMenus next){menus.close();menus=Objects.requireNonNull(next);}
    private final VerificationLobby lobby;
    private final String invite;
    private final long lease;
    private final int reopenSeconds;
    private final boolean force;
    private final BukkitTask refresh;
    private final Map<UUID,Long> lastShown=new HashMap<>();
    private final Set<UUID> explicitLink=new HashSet<>(),checkingNotice=new HashSet<>();
    private final java.util.concurrent.ConcurrentMap<UUID,Long> checkingUntil=new ConcurrentHashMap<>();
    private final Map<UUID,Boolean> wasVerified=new HashMap<>();
    private volatile boolean active=true;
    private volatile CachedSnapshot cachedSnapshot;
    private record CachedSnapshot(long created,String json){}
    private record Trust(String profile,long until,TaskScope task){}
    record EditAuthorization(UUID session,String identity,String profile,TaskScope task){}
    TaskScope task(UUID player){var a=editAuthorization(player);return a==null?null:a.task();}
    private final java.util.concurrent.ConcurrentMap<UUID,Trust> trusted=new ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<UUID,String> playerNames=new ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<UUID,String> primaryGroups=new ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<UUID,String> directGroups=new ConcurrentHashMap<>();
    private final Map<UUID,Long> lastRefreshHint=new HashMap<>();
    private int rankSample;
    private final java.util.concurrent.ConcurrentMap<UUID,String> liveTextures=new ConcurrentHashMap<>();
    EditAuthorization editAuthorization(UUID player){
        var s=state.get(player);var t=trusted.get(player);long now=System.currentTimeMillis();
        if(!active||s==null||t==null||t.until()<=now||!s.verified(now))return null;
        if(org.bukkit.Bukkit.isPrimaryThread()){
            Player p=plugin.getServer().getPlayer(player);
            if(p==null||!Objects.equals(s.identity(),identities.resolve(p)))return null;
        }
        if(state.get(player)!=s||trusted.get(player)!=t)return null;
        return new EditAuthorization(s.session(),s.identity(),t.profile(),t.task());
    }
    String profile(UUID player){var a=editAuthorization(player);return a==null?null:a.profile();}
    String linkedIdentity(UUID player){
        var s=state.get(player);
        if(!active||s==null||!s.verified(System.currentTimeMillis()))return null;
        if(org.bukkit.Bukkit.isPrimaryThread()){
            Player p=plugin.getServer().getPlayer(player);
            if(p==null||!Objects.equals(s.identity(),identities.resolve(p)))return null;
        }
        return s.identity();
    }
    VerificationState.Session session(UUID player){return active?state.get(player):null;}
    boolean authorized(UUID player){return linkedIdentity(player)!=null;}
    boolean forced(){return force;}
    VerificationGate(OrionBridge plugin,YamlConfiguration cfg)throws Exception{this(plugin,cfg,null);}
    VerificationGate(OrionBridge plugin,YamlConfiguration cfg,VerificationState previous)throws Exception{
        this.state=previous==null?new VerificationState():previous.forReload(System.currentTimeMillis());
        this.plugin=plugin;identities=plugin.identities();
        invite=VerificationMenus.validInvite(cfg.getString("verification.discord-invite",""));lease=Math.max(15,Math.min(60,cfg.getInt("verification.lease-seconds",60)))*1000L;
        reopenSeconds=Math.max(0,Math.min(300,cfg.getInt("verification.reopen-seconds",15)));
        force=cfg.getBoolean("verification.force",true);
        lobby=new VerificationLobby(plugin,cfg);
        menus=new VerificationMenus(plugin,cfg);
        for(Player p:plugin.getServer().getOnlinePlayers()){var s=state.join(p.getUniqueId(),identities.resolve(p));beginCheck(p,s);}
        plugin.getServer().getPluginManager().registerEvents(this,plugin);
        refresh=plugin.getServer().getScheduler().runTaskTimer(plugin,()->plugin.metrics().measure("verification",this::sample),20L,20L);
    }
    private boolean restricted(Player p){
        if(!active)return false;
        if(!force)return checkingUntil.getOrDefault(p.getUniqueId(),0L)>System.currentTimeMillis();
        var s=state.get(p.getUniqueId());
        if(s==null||!s.verified(System.currentTimeMillis()))return true;
        // AuthMe logout/re-authentication cannot use the previous lease between samples.
        return org.bukkit.Bukkit.isPrimaryThread()&&!Objects.equals(s.identity(),identities.resolve(p));
    }
    private boolean sameSession(Player p,VerificationState.Session old){
        var current=state.get(p.getUniqueId());
        return active&&p.isOnline()&&current!=null&&current.identity()!=null&&Objects.equals(current.identity(),identities.fresh(p))&&current.session().equals(old.session());
    }
    private boolean same(Player p,VerificationState.Session old){
        var current=state.get(p.getUniqueId());
        return sameSession(p,old)&&Objects.equals(current.request(),old.request())&&Objects.equals(current.claimant(),old.claimant());
    }
    private void menuAction(Player p,VerificationState.Session old,String action){
        if(!sameSession(p,old)){plugin.messages().send(p,"verification.feedback-stale");return;}
        String feedback;
        var current=state.get(p.getUniqueId());long now=System.currentTimeMillis();
        switch(action){
            case "refresh"->{feedback="verification.feedback-refresh";if(now-lastRefreshHint.getOrDefault(p.getUniqueId(),0L)>=1000){lastRefreshHint.put(p.getUniqueId(),now);cachedSnapshot=null;plugin.signal("verification");}}
            case "request"->{
                if(current.verified(now)||current.linked()!=null)feedback="verification.feedback-linked";
                else if(!same(p,old))feedback="verification.feedback-updated";
                else{
                    var next=state.requestLocal(p.getUniqueId(),now);
                    if(next==current)feedback="verification.feedback-cooldown";
                    else{cachedSnapshot=null;plugin.signal("verification");feedback=next.hasCode(now)?"verification.feedback-code":"verification.feedback-request";}
                }
            }
            case "confirm"->{
                if(!same(p,old)||!state.confirm(p.getUniqueId(),old.request(),old.claimant(),now))feedback="verification.feedback-confirm-error";
                else{cachedSnapshot=null;plugin.signal("verification");feedback="verification.feedback-confirm";}
            }
            case "close"->{if(force&&!current.verified(now))lastShown.put(p.getUniqueId(),now);else lastShown.remove(p.getUniqueId());p.closeInventory();plugin.messages().send(p,"verification.feedback-close");return;}
            default->{return;}
        }
        show(p,feedback);
    }
    void refreshAfterReload(){for(Player p:plugin.getServer().getOnlinePlayers())if(p.isOnline()&&restricted(p))try{show(p);}catch(RuntimeException|LinkageError e){plugin.getLogger().warning("Verification menu could not reopen; /ob link remains available.");}}
    private void beginCheck(Player p,VerificationState.Session s){
        if(s==null||s.identity()==null||s.verified(System.currentTimeMillis())||state.unlinkedKnown(s)||!checkingNotice.add(p.getUniqueId()))return;
        checkingUntil.put(p.getUniqueId(),System.currentTimeMillis()+15000);
        plugin.messages().send(p,"verification.checking");
        cachedSnapshot=null;plugin.signal("verification");
    }
    private void endCheck(Player p,String message){
        checkingUntil.remove(p.getUniqueId());
        if(checkingNotice.remove(p.getUniqueId()))plugin.messages().send(p,message);
    }
    private void show(Player p){show(p,null);}
    private void show(Player p,String feedback){
        if(!active||!p.isOnline())return;
        var s=state.expireChallenge(p.getUniqueId(),System.currentTimeMillis());if(s==null)return;
        long now=System.currentTimeMillis();
        // Do not open a modal/inventory over AuthMe's login flow.
        if(s.identity()==null||!Objects.equals(s.identity(),identities.fresh(p))){
            if(!lastShown.containsKey(p.getUniqueId()))plugin.messages().send(p,"verification.authenticate-first");
            lastShown.put(p.getUniqueId(),now);return;
        }
        // Unknown is not unlinked. Wait for a signed, session-bound answer.
        if(s.linked()==null&&!state.unlinkedKnown(s)){
            beginCheck(p,s);
            if(force)lobby.enter(p,s.identity());return;
        }
        if(state.unlinkedKnown(s))endCheck(p,"verification.check-unlinked");
        if((force||explicitLink.contains(p.getUniqueId()))&&s.linked()==null&&s.request()==null){
            var next=state.requestLocal(p.getUniqueId(),now);
            if(next!=s){s=next;cachedSnapshot=null;plugin.signal("verification");}
        }
        if(s.verified(now)){
            if(!lobby.restore(p,s.identity()))plugin.messages().send(p,"verification.return-unavailable");
        }else if(force)lobby.enter(p,s.identity());
        lastShown.put(p.getUniqueId(),now);
        Component notice=feedback==null?Component.empty():plugin.messages().render(feedback);
        if(feedback!=null)p.sendMessage(notice);
        var displayed=s;
        menus.show(p,displayed,invite,notice,()->menuAction(p,displayed,"request"),()->menuAction(p,displayed,"refresh"),()->menuAction(p,displayed,"confirm"),()->menuAction(p,displayed,"close"));

    }
    boolean playerCommand(Player p,String[] args){
        if(!active)return false;
        UUID id=p.getUniqueId();String identity=identities.fresh(p);
        var current=state.get(id);
        if(current==null||!Objects.equals(current.identity(),identity)){
            trusted.remove(id);if(plugin.roles()!=null)plugin.roles().clear(id);
            state.join(id,identity);lastShown.remove(id);explicitLink.remove(id);checkingNotice.remove(id);checkingUntil.remove(id);beginCheck(p,state.get(id));
        }
        if(identity==null&&args.length==1&&args[0].equalsIgnoreCase("link")){
            plugin.messages().send(p,"verification.authenticate-link");return true;
        }
        if(args.length==1&&args[0].equalsIgnoreCase("return")){
            if(!authorized(p.getUniqueId())){plugin.messages().send(p,"verification.return-required");return true;}
            plugin.messages().send(p,lobby.restore(p,identity)?"verification.return-ok":"verification.return-unavailable");return true;
        }
        if(args.length==0||args.length==1&&Set.of("account","help").contains(args[0].toLowerCase(Locale.ROOT))){show(p);return true;}
        if(args.length==1&&args[0].equalsIgnoreCase("link")){
            if(!invite.isBlank()&&!authorized(p.getUniqueId()))p.sendMessage(plugin.messages().render("verification.invite","invite",invite).clickEvent(net.kyori.adventure.text.event.ClickEvent.openUrl(invite)));
            explicitLink.add(id);
            long now=System.currentTimeMillis();var s=state.expireChallenge(p.getUniqueId(),now);if(s!=null&&(s.verified(now)||s.linked()!=null)){show(p,s.verified(now)?"verification.feedback-linked":"verification.feedback-refresh");return true;}
            if(s!=null&&state.unlinkedKnown(s)&&s.request()==null){var next=state.requestLocal(p.getUniqueId(),now);if(next!=s){cachedSnapshot=null;plugin.signal("verification");show(p,next.hasCode(now)?"verification.feedback-code":"verification.feedback-request");return true;}}
            show(p);return true;
        }
        if(args.length==2&&args[0].equalsIgnoreCase("confirm")){
            var s=state.get(p.getUniqueId());
            try{if(s!=null&&state.confirm(p.getUniqueId(),UUID.fromString(args[1]),s.claimant(),System.currentTimeMillis())){cachedSnapshot=null;plugin.signal("verification");show(p,"verification.feedback-confirm");}else show(p,"verification.feedback-confirm-error");}catch(IllegalArgumentException ignored){show(p,"verification.feedback-confirm-error");}
            return true;
        }
        return false;
    }
    String snapshot(){
        if(!active)return "{\"protocol\":2,\"sessions\":[]}";
        long nanos=System.nanoTime();var cached=cachedSnapshot;if(cached!=null&&nanos-cached.created()<250_000_000L)return cached.json();
        List<String> rows=new ArrayList<>();long now=System.currentTimeMillis();
        for(var s:state.snapshot()){
            if(s.identity()==null||rows.size()>=2000)continue;
            String direct=directGroups.get(s.player()),texture=liveTextures.getOrDefault(s.player(),"");
            if(texture.isEmpty())texture=plugin.observedTexture(s.player());
            rows.add("{\"player\":"+q(s.player().toString())+",\"name\":"+q(playerNames.getOrDefault(s.player(),""))+",\"texture\":"+q(texture)+",\"session\":"+q(s.session().toString())+",\"identity\":"+q(s.identity())+",\"request\":"+(s.request()==null?"null":q(s.request().toString()))+",\"regenerate\":"+s.regenerate()+",\"hasCode\":"+s.hasCode(now)+",\"unlinkedKnown\":"+state.unlinkedKnown(s)+(s.hasCode(now)?",\"localCode\":"+q(s.code())+",\"codeUntil\":"+s.codeUntil():"")+",\"claimant\":"+(s.claimant()==null?"null":q(s.claimant()))+",\"confirmed\":"+s.confirmed()+",\"leaseUntil\":"+s.leaseUntil()+",\"primaryGroup\":"+q(primaryGroups.getOrDefault(s.player(),""))+(direct!=null?",\"directGroups\":"+direct:"")+"}");
        }
        String json="{\"protocol\":2,\"batchVerification\":true,\"interactiveBatch\":true,\"framedVerification\":true,\"localCodes\":true,\"linkStatus\":true,\"rankGroups\":"+(plugin.roles()==null?"[]":plugin.roles().availableGroups())+",\"discordRankConfig\":"+(plugin.roles()!=null&&plugin.roles().discordManaged())+",\"managedGroups\":"+(plugin.roles()==null?"{}":plugin.roles().managedGroupsJson())+",\"privilegedGroups\":"+(plugin.roles()==null?"{}":plugin.roles().privilegedGroupsJson())+",\"resumeChallenges\":true,\"shortCodes\":true,\"taskScopes\":true,\"leaseSeconds\":"+(lease/1000)+",\"forced\":"+force+",\"sessions\":["+String.join(",",rows)+"]}";
        cachedSnapshot=new CachedSnapshot(nanos,json);return json;
    }
    private static String q(String v){return OrionBridge.quote(v);}
    String action(String body){
        if(!active)return "CLOSED";
        CompletableFuture<String> result=new CompletableFuture<>();
        try{plugin.getServer().getScheduler().runTask(plugin,()->{
            if(result.isDone())return;
            try{result.complete(execute(body));}catch(RuntimeException e){result.complete("INVALID");}
        });return result.get(3,TimeUnit.SECONDS);}
        catch(InterruptedException e){Thread.currentThread().interrupt();result.cancel(false);return "BUSY";}
        catch(ExecutionException|TimeoutException|RuntimeException e){result.cancel(false);return "BUSY";}
    }
    String batch(String body){
        if(!active)return "{\"results\":[]}";
        String[] rows;
        try{rows=VerificationBatch.decode(body);}catch(IllegalArgumentException e){return "{\"results\":[]}";}
        // Bounded signed batch for lease/restriction or interactive challenge updates.
        // Every row still validates the current authenticated identity and session.
        CompletableFuture<String> result=new CompletableFuture<>();
        try{
            plugin.getServer().getScheduler().runTask(plugin,()->{
                if(result.isDone())return;
                List<String> receipts=new ArrayList<>();
                for(String row:rows){
                    if(result.isDone())return;
                    String value="INVALID";
                    if(row.startsWith("LEASE\n")||row.startsWith("RESTRICT\n")||row.startsWith("OFFER\n")||row.startsWith("RESUME\n")||row.startsWith("CLAIM\n")||row.startsWith("ROTATE\n")||row.startsWith("UNLINKED\n"))try{value=execute(row);}catch(RuntimeException ignored){}
                    receipts.add(q(value));
                }
                result.complete("{\"results\":["+String.join(",",receipts)+"]}");
            });
            return result.get(3,TimeUnit.SECONDS);
        }catch(InterruptedException e){Thread.currentThread().interrupt();result.cancel(false);return "{\"results\":[]}";}
        catch(ExecutionException|TimeoutException|RuntimeException e){result.cancel(false);return "{\"results\":[]}";}
    }
    private String execute(String body){
        if(!active)return "CLOSED";
        String[] fields=body.split("\n",-1);if(fields.length<5)return "INVALID";
        UUID player=UUID.fromString(fields[1]),session=UUID.fromString(fields[2]);String identity=fields[3];
        if(!SanctionState.validIdentity(identity))return "INVALID";
        Player p=plugin.getServer().getPlayer(player);
        if(p==null||!p.isOnline()||!identity.equals(identities.fresh(p)))return "STALE";
        long now=System.currentTimeMillis();String result;
        var prior=state.get(player);
        switch(fields[0]){
            case "OFFER"->{if(fields.length!=7)return "INVALID";result=state.offer(player,session,identity,UUID.fromString(fields[4]),fields[5],Long.parseLong(fields[6]),now);}
            case "RESUME"->{if(fields.length!=8)return "INVALID";result=state.resume(player,session,identity,fields[4].equals("-")?null:UUID.fromString(fields[4]),UUID.fromString(fields[5]),fields[6],Long.parseLong(fields[7]),now);}
            case "UNLINKED"->{if(fields.length!=5||!fields[4].equals("-"))return "INVALID";result=state.markUnlinked(player,session,identity);}
            case "ROTATE"->{if(fields.length!=5)return "INVALID";result=state.rotateLocal(player,session,identity,UUID.fromString(fields[4]),now);}
            case "CLAIM"->{if(fields.length!=7)return "INVALID";result=state.claim(player,session,identity,UUID.fromString(fields[4]),fields[5],new String(Base64.getUrlDecoder().decode(fields[6]),StandardCharsets.UTF_8),now);}
            case "LEASE"->{
                if(fields.length<7||fields.length>11)return "INVALID";
                String profile=fields.length>=8?fields[7]:"";
                String groups=fields.length>=9?fields[8]:"";
                long trustUntil=fields.length>=10?Long.parseLong(fields[9]):Long.parseLong(fields[6]);
                trustUntil=Math.min(trustUntil,Long.parseLong(fields[6]));
                TaskScope task=fields.length==11?TaskScope.parse(fields[10],now):null;
                if(task!=null&&(profile.isEmpty()||trustUntil>task.expires()))return "INVALID";
                if(!groups.isEmpty()&&(groups.split(",",-1).length>10||Arrays.stream(groups.split(",",-1)).anyMatch(token->!token.matches("[a-z0-9_-]{1,40}|![a-z0-9_-]{1,40}:[a-f0-9]{64}"))))return "INVALID";
                if(!profile.isEmpty()&&!profile.matches("[a-z0-9_-]{1,40}"))return "INVALID";
                result=state.lease(player,session,identity,fields[4],Long.parseLong(fields[5]),Long.parseLong(fields[6]),now,lease);
                if(result.equals("APPLIED")){
                    if(profile.isEmpty())trusted.remove(player);else trusted.put(player,new Trust(profile,trustUntil,task));
                    if(plugin.roles()!=null)try{
                        Set<String> desired=groups.isEmpty()||plugin.moderation()!=null&&plugin.moderation().denied(player,SanctionState.Kind.ROLE_SUSPENSION)?Set.of():new HashSet<>(Arrays.asList(groups.split(",")));
                        plugin.roles().sync(p,desired,Long.parseLong(fields[6]));
                    }catch(RuntimeException e){plugin.getLogger().warning("Managed rank reconciliation failed; prior temporary grants expire.");}
                }
            }
            case "RESTRICT"->{if(fields.length!=5)return "INVALID";result=state.restrict(player,session,identity,Long.parseLong(fields[4]),now);if(result.equals("APPLIED")){trusted.remove(player);if(plugin.roles()!=null)plugin.roles().clear(player);}}
            default->{return "INVALID";}
        }
        if(result.equals("APPLIED")){
            cachedSnapshot=null;
            var current=state.get(player);boolean verified=current.verified(now);
            boolean linking=prior!=null&&prior.confirmed()&&verified;
            boolean firstLease=verified&&(prior==null||!prior.verified(now));
            if(linking){plugin.activity("linked","player",p.getName());}
            else if(firstLease){plugin.activity("authorized","player",p.getName());}
            String feedback=null;
            if(linking)feedback="verification.feedback-success";
            else if(("OFFER".equals(fields[0])||"RESUME".equals(fields[0]))&&(prior==null||!prior.hasCode(now)))feedback="verification.feedback-code";
            else if("ROTATE".equals(fields[0])){feedback=current.hasCode(now)?"verification.feedback-code":"verification.feedback-request";plugin.signal("verification");}
            else if("CLAIM".equals(fields[0])&&(prior==null||prior.claimant()==null))feedback="verification.feedback-claimed";
            boolean interactive=lastShown.containsKey(player)||explicitLink.contains(player);
            if("UNLINKED".equals(fields[0])){boolean checking=checkingNotice.contains(player);endCheck(p,"verification.check-unlinked");if(force||checking||explicitLink.contains(player)){explicitLink.add(player);show(p);}return result;}
            if("RESTRICT".equals(fields[0]))endCheck(p,"verification.check-denied");
            if(firstLease)endCheck(p,"verification.check-authorized");
            if(firstLease&&!linking&&!explicitLink.contains(player)){lastShown.remove(player);if(!lobby.restore(p,current.identity()))plugin.messages().send(p,"verification.return-unavailable");wasVerified.put(player,verified);return result;}
            if(("ROTATE".equals(fields[0])&&current.hasCode(now))||("CLAIM".equals(fields[0])&&current.claimant()!=null&&!current.confirmed())||interactive&&(feedback!=null||firstLease||"RESTRICT".equals(fields[0]))||force&&!verified&&"RESTRICT".equals(fields[0]))show(p,feedback);
            else if(linking)plugin.messages().send(p,"verification.feedback-success");
            if(firstLease&&!interactive&&!lobby.restore(p,current.identity()))plugin.messages().send(p,"verification.return-unavailable");
            wasVerified.put(player,verified);
        }
        return result;
    }
    void invalidateRankPolicy(){cachedSnapshot=null;plugin.signal("verification");}
    void rankChanged(UUID id){
        if(!active||plugin.roles()==null)return;
        String primary=plugin.roles().primary(id),direct=plugin.roles().directGroups(id);
        String oldPrimary=primaryGroups.put(id,primary),oldDirect=direct!=null?directGroups.put(id,direct):directGroups.remove(id);
        if(!Objects.equals(oldPrimary,primary)||!Objects.equals(oldDirect,direct)){cachedSnapshot=null;plugin.signal("verification");}
    }
    private void sample(){
        cachedSnapshot=null;
        long now=System.currentTimeMillis();
        state.pruneDetached(now);
        boolean sampleRanks=++rankSample%5==0,rankChanged=false;
        for(Player p:plugin.getServer().getOnlinePlayers()){
            UUID id=p.getUniqueId();playerNames.put(id,p.getName());if(sampleRanks||!liveTextures.containsKey(id)){String texture="";try{texture=OrionBridge.textureId(p.getPlayerProfile().getTextures().getSkin());}catch(RuntimeException ignored){}liveTextures.put(id,texture);}
            String identity=identities.resolve(p);var s=state.get(id);
            if(plugin.roles()!=null){
                String primary=plugin.roles().primary(id);
                if(!Objects.equals(primaryGroups.put(id,primary),primary))rankChanged=true;
                if(sampleRanks||!directGroups.containsKey(id)){
                    String groups=plugin.roles().directGroups(id),old=groups!=null?directGroups.put(id,groups):directGroups.remove(id);
                    if(!Objects.equals(old,groups))rankChanged=true;
                }
            }
            if(s==null||!Objects.equals(s.identity(),identity)){trusted.remove(id);if(plugin.roles()!=null)plugin.roles().clear(id);s=state.join(id,identity,now);lastShown.remove(id);explicitLink.remove(id);checkingNotice.remove(id);checkingUntil.remove(id);beginCheck(p,s);cachedSnapshot=null;plugin.signal("verification");if(force)show(p);}
            s=state.expireChallenge(id,now);
            if(checkingUntil.getOrDefault(id,Long.MAX_VALUE)<=now){checkingUntil.remove(id);if(checkingNotice.contains(id))plugin.messages().send(p,force?"verification.check-delayed-required":"verification.check-delayed-optional");}
            boolean verified=s.verified(now),before=Boolean.TRUE.equals(wasVerified.put(id,verified));
            if(!verified&&before){trusted.remove(id);if(plugin.roles()!=null)plugin.roles().clear(id);}
            if(force&&!verified&&(before||reopenSeconds>0&&now-lastShown.getOrDefault(id,now)>=reopenSeconds*1000L))show(p);
        }
        if(rankChanged)plugin.signal("verification");
    }
    private boolean allowedCommand(Player p,String message){
        String[] parts=message.substring(1).trim().split("\\s+");
        String cmd=parts[0].toLowerCase(Locale.ROOT);
        Command resolved=plugin.getServer().getCommandMap().getCommand(cmd);
        if(resolved instanceof PluginIdentifiableCommand owned&&owned.getPlugin()==plugin&&resolved.getName().equals("ob")){
            return parts.length==1||parts.length==2&&Set.of("link","account","help").contains(parts[1].toLowerCase(Locale.ROOT))||parts.length==3&&parts[1].equalsIgnoreCase("help")||parts.length==3&&parts[1].equalsIgnoreCase("confirm")&&parts[2].matches("[a-fA-F0-9-]{36}");
        }
        if(AuthCommands.allowed(plugin.getServer(),resolved))return true;
        AuthCommands.warnIfUnresolved(plugin,cmd);
        return false;
    }
    @EventHandler(priority=EventPriority.LOWEST) public void join(PlayerJoinEvent e){Player p=e.getPlayer();trusted.remove(p.getUniqueId());var joined=state.join(p.getUniqueId(),identities.resolve(p));beginCheck(p,joined);cachedSnapshot=null;plugin.signal("verification");if(force){plugin.getServer().getScheduler().runTaskLater(plugin,()->{var current=state.get(p.getUniqueId());if(active&&p.isOnline()&&current!=null&&current.session().equals(joined.session())&&!current.verified(System.currentTimeMillis()))show(p);},10L);}}
    @EventHandler(priority=EventPriority.MONITOR) public void quit(PlayerQuitEvent e){UUID id=e.getPlayer().getUniqueId();state.quit(id);cachedSnapshot=null;plugin.signal("verification");lobby.forget(id);trusted.remove(id);primaryGroups.remove(id);directGroups.remove(id);lastRefreshHint.remove(id);playerNames.remove(id);liveTextures.remove(id);if(plugin.roles()!=null)plugin.roles().clear(id);identities.forget(id);lastShown.remove(id);explicitLink.remove(id);checkingNotice.remove(id);checkingUntil.remove(id);wasVerified.remove(id);}
    @EventHandler(priority=EventPriority.MONITOR) public void respawn(PlayerRespawnEvent e){if(restricted(e.getPlayer()))plugin.getServer().getScheduler().runTask(plugin,()->show(e.getPlayer()));}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void move(PlayerMoveEvent e){
        if(restricted(e.getPlayer())&&e.getTo()!=null&&(e.getFrom().getWorld()!=e.getTo().getWorld()||e.getFrom().getX()!=e.getTo().getX()||e.getFrom().getY()!=e.getTo().getY()||e.getFrom().getZ()!=e.getTo().getZ()))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void teleport(PlayerTeleportEvent e){if(restricted(e.getPlayer())&&!lobby.allowed(e))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void breakBlock(BlockBreakEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void placeBlock(BlockPlaceEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void empty(PlayerBucketEmptyEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void fill(PlayerBucketFillEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void interact(PlayerInteractEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void armorStand(PlayerArmorStandManipulateEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void entity(PlayerInteractEntityEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void entityAt(PlayerInteractAtEntityEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void hangingPlace(org.bukkit.event.hanging.HangingPlaceEvent e){if(e.getPlayer()!=null&&restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void hangingBreak(org.bukkit.event.hanging.HangingBreakByEntityEvent e){if(e.getRemover() instanceof Player p&&restricted(p))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void drop(PlayerDropItemEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void pickup(EntityPickupItemEvent e){if(e.getEntity() instanceof Player p&&restricted(p))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void swap(PlayerSwapHandItemsEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void consume(PlayerItemConsumeEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void fish(PlayerFishEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void enter(VehicleEnterEvent e){if(e.getEntered() instanceof Player p&&restricted(p))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void open(InventoryOpenEvent e){if(e.getPlayer() instanceof Player p&&restricted(p)&&!VerificationMenus.owns(e.getInventory()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void click(InventoryClickEvent e){if(e.getWhoClicked() instanceof Player p&&restricted(p)&&!VerificationMenus.owns(e.getView().getTopInventory()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void drag(InventoryDragEvent e){if(e.getWhoClicked() instanceof Player p&&restricted(p))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void chat(AsyncChatEvent e){if(restricted(e.getPlayer()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void command(PlayerCommandPreprocessEvent e){if(restricted(e.getPlayer())&&!allowedCommand(e.getPlayer(),e.getMessage()))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void damage(EntityDamageByEntityEvent e){
        if(e.getDamager() instanceof Player p&&restricted(p))e.setCancelled(true);
        if(e.getDamager() instanceof Projectile projectile&&projectile.getShooter() instanceof Player p&&restricted(p))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void hurt(EntityDamageEvent e){if(e.getEntity() instanceof Player p&&restricted(p))e.setCancelled(true);}
    @Override public void close(){active=false;refresh.cancel();HandlerList.unregisterAll(this);menus.close();state.clear();trusted.clear();primaryGroups.clear();directGroups.clear();lastRefreshHint.clear();playerNames.clear();liveTextures.clear();checkingNotice.clear();checkingUntil.clear();explicitLink.clear();}
}
