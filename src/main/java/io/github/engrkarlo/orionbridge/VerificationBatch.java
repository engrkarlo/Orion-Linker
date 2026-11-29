package io.github.engrkarlo.orionbridge;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Unambiguous, bounded signed batch framing. Keep legacy clients compatible. */
final class VerificationBatch {
    private VerificationBatch(){}
    static String[] decode(String body){
        if(body==null||body.length()>65536)throw new IllegalArgumentException("Batch size");
        boolean framed=body.startsWith("B64\n");
        String[] rows=framed?body.substring(4).split("\\n",-1):body.split("\\n\\n",-1);
        if(rows.length==0||rows.length>64)throw new IllegalArgumentException("Batch count");
        for(int i=0;i<rows.length;i++){
            if(framed){
                if(rows[i].isEmpty()||rows[i].length()>5464)throw new IllegalArgumentException("Record size");
                rows[i]=new String(Base64.getUrlDecoder().decode(rows[i]),StandardCharsets.UTF_8);
            }
            if(rows[i].isEmpty()||rows[i].getBytes(StandardCharsets.UTF_8).length>4096)throw new IllegalArgumentException("Record size");
        }
        return rows;
    }
}
