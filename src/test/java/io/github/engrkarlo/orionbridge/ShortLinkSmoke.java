package io.github.engrkarlo.orionbridge;
import java.util.UUID;
public final class ShortLinkSmoke {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        long t=1000000;var state=new VerificationState();var player=UUID.randomUUID();String identity="authme:realm:player",discord="123456789012345678";
        state.join(player,identity,t);var first=state.request(player,t);
        check(state.offer(player,first.session(),identity,first.request(),"a1b2c3",t+300000,t).equals("APPLIED"));
        check(state.request(player,t+1000).request().equals(first.request()));
        state.quit(player,t+2000);var rejoined=state.join(player,identity,t+3000);
        check(rejoined.code().equals("a1b2c3")&&rejoined.codeUntil()==t+300000&&!rejoined.session().equals(first.session()));
        check(state.claim(player,first.session(),identity,first.request(),discord,"Player",t+4000).equals("STALE"));
        check(state.claim(player,rejoined.session(),identity,first.request(),discord,"Player",t+4000).equals("APPLIED"));
        check(state.confirm(player,first.request(),discord,t+5000));
        check(state.lease(player,rejoined.session(),identity,discord,t+6000,t+66000,t+6000,60000).equals("APPLIED"));
        check(state.request(player,t+70000).request()==null);
        System.out.println("ShortLinkSmoke passed");
    }
}
