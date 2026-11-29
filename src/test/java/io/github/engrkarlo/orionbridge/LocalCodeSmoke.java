package io.github.engrkarlo.orionbridge;
import java.util.UUID;
public final class LocalCodeSmoke {
 public static void main(String[] args){
  var state=new VerificationState();var p=UUID.randomUUID();long now=System.currentTimeMillis();String identity="java:"+"a".repeat(32);
  state.join(p,null,now);if(state.requestLocal(p,now).hasCode(now))throw new AssertionError("Unauthenticated code");
  var s=state.join(p,identity,now);if(state.requestLocal(p,now).hasCode(now))throw new AssertionError("Unknown link status");
  if(!state.markUnlinked(p,s.session(),identity).equals("APPLIED"))throw new AssertionError("Signed unlinked status");var first=state.requestLocal(p,now);
  if(!first.hasCode(now)||first.code().length()!=6||first.verified(now)||first.request()==null)throw new AssertionError("Local code");
  if(state.requestLocal(p,now+1)!=first)throw new AssertionError("Cooldown");
  if(!state.rotateLocal(p,s.session(),identity,first.request(),now+2).equals("APPLIED"))throw new AssertionError("Collision rotation");
  var next=state.get(p);if(first.code().equals(next.code())||first.request().equals(next.request()))throw new AssertionError("Stale code");
  if(!state.claim(p,s.session(),identity,first.request(),"123456789012345678","Player",now+3).equals("STALE"))throw new AssertionError("Old request");
  if(!state.claim(p,s.session(),identity,next.request(),"123456789012345678","Player",now+3).equals("APPLIED"))throw new AssertionError("Claim");
  if(!state.confirm(p,next.request(),"123456789012345678",now+4)||state.get(p).verified(now+4))throw new AssertionError("Confirmation is not authorization");
 }
}
