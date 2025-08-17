import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.concurrent.TimeUnit;


public class CrptApi {

    private final long timeWindowMillis;
    private final int requestLimit;
    private final Deque<Long> requestTimestamps = new ArrayDeque<>();

    private final HttpClient http = HttpClient.newHttpClient();
    private final String baseUrl; 
    private final String bearerToken;

    public CrptApi(TimeUnit timeUnit, int requestLimit, String baseUrl, String bearerToken) {
        if (requestLimit <= 0) throw new IllegalArgumentException("requestLimit must be > 0");
        this.timeWindowMillis = timeUnit.toMillis(1);
        this.requestLimit = requestLimit;
        this.baseUrl = baseUrl;
        this.bearerToken = bearerToken;
    }

    public String createIntroduceGoods(IntroductionDocument doc, String detachedSignB64, String productGroup)
            throws IOException, InterruptedException {

        waitForSlot();

        String docJson = Json.toJson(doc);
        String productDocumentB64 = Base64.getEncoder().encodeToString(docJson.getBytes(StandardCharsets.UTF_8));

        Json.Obj body = Json.obj(
                "document_format", "MANUAL",
                "product_document", productDocumentB64,
                "type", "LP_INTRODUCE_GOODS",
                "signature", detachedSignB64
        );
        String bodyJson = Json.toJson(body);

        String url = baseUrl + "/lk/documents/create?pg=" +
                URLEncoder.encode(productGroup, StandardCharsets.UTF_8);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + bearerToken)
                .POST(HttpRequest.BodyPublishers.ofString(bodyJson))
                .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() / 100 != 2) {
            throw new IOException("API error: HTTP " + resp.statusCode() + " -> " + resp.body());
        }
        return resp.body();
    }

    private synchronized void waitForSlot() {
        long now = Instant.now().toEpochMilli();

        while (!requestTimestamps.isEmpty() && now - requestTimestamps.peekFirst() >= timeWindowMillis) {
            requestTimestamps.pollFirst();
        }

        while (requestTimestamps.size() >= requestLimit) {
            long oldest = requestTimestamps.peekFirst();
            long sleepMs = timeWindowMillis - (now - oldest);
            if (sleepMs > 0) {
                try {
                    wait(sleepMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            now = Instant.now().toEpochMilli();
            while (!requestTimestamps.isEmpty() && now - requestTimestamps.peekFirst() >= timeWindowMillis) {
                requestTimestamps.pollFirst();
            }
        }

        requestTimestamps.addLast(now);
        notifyAll();
    }

    public static class IntroductionDocument {
        public Description description; 
        public String doc_id;
        public String doc_status;
        public String doc_type;           
        public Boolean importRequest;
        public String owner_inn;           
        public String participant_inn;
        public String producer_inn;
        public String production_date;     
        public String production_type;     
        public Product[] products;
        public String reg_date;            
        public String reg_number;

        public static class Description {
            public String participantInn;
        }

        public static class Product {
            public String certificate_document;        
            public String certificate_document_date;   
            public String certificate_document_number;
            public String owner_inn;
            public String producer_inn;
            public String production_date;             
            public String tnved_code;                  
            public String uit_code;                    
            public String uitu_code;
        }
    }

    // ПРИМЕР ИСПОЛЬЗОВАНИЯ
    public static void main(String[] args) throws Exception {
        String token = "<ВАШ_BEARER_TOKEN>";
        CrptApi api = new CrptApi(TimeUnit.SECONDS, 5, "https://ismp.crpt.ru/api/v3", token);

        IntroductionDocument doc = new IntroductionDocument();
        doc.doc_type = "LP_INTRODUCE_GOODS";
        doc.owner_inn = "7700000000";
        doc.participant_inn = "7700000000";
        doc.producer_inn = "7700000000";
        doc.production_date = "2023-08-10";
        doc.production_type = "OWN_PRODUCTION";

        IntroductionDocument.Product p = new IntroductionDocument.Product();
        p.tnved_code = "6401921000";
        p.uit_code = "010463003407002921wskg1E44R1qym2406401";
        doc.products = new IntroductionDocument.Product[]{ p };

        String signatureB64 = "<ОТКРЕПЛЕННАЯ_ПОДПИСЬ_BASE64>";
        String productGroup = "milk"; 

        String response = api.createIntroduceGoods(doc, signatureB64, productGroup);
        System.out.println(response);
    }

    static class Json {
        static class Obj {
            final String[] kv;
            Obj(String... kv) { this.kv = kv; }
        }
        static Obj obj(String... kv) { return new Obj(kv); }

        static String toJson(Object o) {
            if (o == null) return "null";
            if (o instanceof String) return quote((String)o);
            if (o instanceof Number || o instanceof Boolean) return String.valueOf(o);
            if (o instanceof Obj) {
                StringBuilder sb = new StringBuilder("{");
                String[] kv = ((Obj)o).kv;
                for (int i = 0; i < kv.length; i += 2) {
                    if (i > 0) sb.append(',');
                    sb.append(quote(kv[i])).append(':').append(toJson(kv[i+1]));
                }
                return sb.append('}').toString();
            }
            if (o.getClass().isArray()) {
                Object[] arr = (Object[]) o;
                StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < arr.length; i++) {
                    if (i > 0) sb.append(',');
                    sb.append(toJson(arr[i]));
                }
                return sb.append(']').toString();
            }
         
            StringBuilder sb = new StringBuilder("{");
            var fields = o.getClass().getFields();
            boolean first = true;
            try {
                for (var f : fields) {
                    Object v = f.get(o);
                    if (!first) sb.append(',');
                    sb.append(quote(f.getName())).append(':').append(toJson(v));
                    first = false;
                }
            } catch (IllegalAccessException e) {
                throw new RuntimeException(e);
            }
            return sb.append('}').toString();
        }

        private static String quote(String s) {
            if (s == null) return "null";
            StringBuilder sb = new StringBuilder("\"");
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"' : sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\b': sb.append("\\b"); break;
                    case '\f': sb.append("\\f"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    default:
                        if (c < 0x20) sb.append(String.format("\\u%04x", (int)c));
                        else sb.append(c);
                }
            }
            return sb.append('"').toString();
        }
    }
}
    
    