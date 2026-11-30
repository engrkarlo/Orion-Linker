package io.github.engrkarlo.orionbridge;
public final class LinkCodeSmoke {
    public static void main(String[] args){
        var random=new java.security.SecureRandom();
        for(int i=0;i<100;i++){String c=LinkCode.generate(random);if(c.length()!=6||!LinkCode.valid(c)||!c.matches(".*[0-9].*")||!c.matches(".*[a-z].*"))throw new AssertionError();}
        if(!LinkCode.valid("a".repeat(32))||LinkCode.valid("invalid"))throw new AssertionError();
        System.out.println("LinkCodeSmoke passed");
    }
}
