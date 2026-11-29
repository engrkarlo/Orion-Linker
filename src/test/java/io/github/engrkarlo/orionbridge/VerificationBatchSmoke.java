package io.github.engrkarlo.orionbridge;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
public final class VerificationBatchSmoke {
    private static String encode(String s){return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));}
    public static void main(String[] args){
        String lease="LEASE\np\ns\ni\nd\n100\n200\n\n\n200",claim="CLAIM\np\ns\ni\nr\nd\nname";
        String[] rows=VerificationBatch.decode("B64\n"+encode(lease)+"\n"+encode(claim));
        if(!Arrays.equals(rows,new String[]{lease,claim}))throw new AssertionError("Blank fields lost");
        if(!Arrays.equals(VerificationBatch.decode(claim+"\n\n"+claim),new String[]{claim,claim}))throw new AssertionError("Legacy batch");
        for(String invalid:new String[]{"B64\n","B64\n%%%","B64\n"+("YQ\n".repeat(64))+"YQ"}){try{VerificationBatch.decode(invalid);throw new AssertionError("Invalid batch accepted");}catch(IllegalArgumentException expected){}}
    }
}
