package com.couchbase.intellij.tree.overview.apis;

import com.couchbase.client.core.deps.com.google.common.reflect.TypeToken;
import com.couchbase.client.java.json.JsonObject;
import com.couchbase.intellij.database.ActiveCluster;
import com.couchbase.intellij.database.ConnectionAuthentication;
import com.couchbase.intellij.database.Permissions;
import com.couchbase.intellij.tree.overview.range.Range;
import com.couchbase.intellij.tree.overview.range.RangeData;
import com.couchbase.intellij.workbench.Log;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.*;
import java.lang.reflect.Type;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

public class CouchbaseRestAPI {

    public static String getMetaDocument(String bucket, String scope, String collection, String id) throws Exception {
        String result = callSingleEndpoint(CouchbaseService.MANAGEMENT, docPath(bucket, scope, collection, id));

        JsonObject object = JsonObject.fromJson(result);
        object.removeKey("json");
        return object.toString();
    }

    public static List<String> listKVDocuments(String bucket, String scope, String collection, int skip, int limit, String start, String end) throws Exception {
        String result = callSingleEndpoint(CouchbaseService.MANAGEMENT, kvDocumentsPath(bucket, scope, collection, skip, limit, start, end));

        Gson gson = new Gson();
        KVDocsList response = gson.fromJson(result, KVDocsList.class);

        return response.getRows().stream()
                .map(KVRow::getId)
                .collect(Collectors.toList());
    }

    /**
     * The REST path of a key-range document listing. The server expects the keys as JSON strings, so the quotes
     * (and anything else the user typed) are percent-encoded: the URL is later parsed with {@code URI}, which
     * rejects a raw {@code "}.
     */
    static String kvDocumentsPath(String bucket, String scope, String collection, int skip, int limit, String start, String end) {
        String filters = "";
        if (start != null) {
            filters += "&startkey=" + jsonStringParam(start);
        }
        if (end != null) {
            filters += "&endkey=" + jsonStringParam(end);
        }
        return collectionPath(bucket, scope, collection) + "/docs?skip=" + skip + "&limit=" + limit + filters + "&include_doc=false";
    }

    /**
     * The REST path of one document. Every segment is percent-encoded: document keys may hold characters that
     * {@code URI} rejects ({@code [ ] " space}) or that change the path ({@code / ? # %}).
     */
    static String docPath(String bucket, String scope, String collection, String id) {
        return collectionPath(bucket, scope, collection) + "/docs/" + pathSegment(id);
    }

    private static String collectionPath(String bucket, String scope, String collection) {
        return "/pools/default/buckets/" + pathSegment(bucket) + "/scopes/" + pathSegment(scope)
                + "/collections/" + pathSegment(collection);
    }

    /** Percent-encodes one path segment ({@code URLEncoder} is for forms, so its {@code +} for a space is undone). */
    static String pathSegment(String value) {
        return java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static final Gson KEY_JSON = new GsonBuilder().disableHtmlEscaping().create();

    private static String jsonStringParam(String value) {
        return java.net.URLEncoder.encode(KEY_JSON.toJson(value), java.nio.charset.StandardCharsets.UTF_8);
    }

    public static Map<String, Integer> getCollectionCounts(String bucket, String scope) throws Exception {

        String payload = "[\n" +
                "  {\n" +
                "    \"step\": 3,\n" +
                "    \"timeWindow\": 360,\n" +
                "    \"start\": -3,\n" +
                "    \"metric\": [\n" +
                "      {\n" +
                "        \"label\": \"name\",\n" +
                "        \"value\": \"kv_collection_item_count\"\n" +
                "      },\n" +
                "      {\n" +
                "        \"label\": \"bucket\",\n" +
                "        \"value\": \"" + bucket + "\"\n" +
                "      },\n" +
                "      {\n" +
                "        \"label\": \"scope\",\n" +
                "        \"value\": \"" + scope + "\"\n" +
                "      }\n" +
                "    ],\n" +
                "    \"nodesAggregation\": \"sum\"\n" +
                "  }\n" +
                "]";

        String content = callPostSingleEndpoint(CouchbaseService.MANAGEMENT, "/pools/default/stats/range/", payload);

        Gson gson = new GsonBuilder().create();

        Type listType = new TypeToken<List<Range>>() {
        }.getType();
        List<Range> ranges = gson.fromJson(content, listType);

        Map<String, Integer> result = new HashMap<>();
        for (Range range : ranges) {
            for (RangeData data : range.getData()) {
                if ("kv_collection_item_count".equals(data.getMetric().getName())) {
                    result.put(data.getMetric().getBucket() + "." + data.getMetric().getScope() + "." + data.getMetric().getCollection(),
                            Integer.valueOf(data.getValues().get(0).get(1).toString()));
                }
            }
        }
        return result;
    }

    public static Map<String, IndexStats> getIndexStats(String bucket, String scope, String collection, String indexName) throws Exception {

        String key = bucket;
        if ("_default".equals(scope) && "_default".equals(collection)) {
            key += ":" + indexName;
        } else {
            key += ":" + scope + ":" + collection + ":" + indexName;
        }

        List<String> calls = callAllEndpoints(CouchbaseService.INDEX, "/api/v1/stats/" + bucket + "." + scope + "." + collection);

        Log.debug("Endpoint results " + calls.size());
        Gson gson = new GsonBuilder().create();

        Map<String, IndexStats> result = new HashMap<>();
        for (String jsonString : calls) {

            if (jsonString != null) {
                Map<String, IndexStats> map = gson.fromJson(jsonString, new TypeToken<Map<String, IndexStats>>() {
                }.getType());

                for (Map.Entry<String, IndexStats> entry : map.entrySet()) {
                    //the index might contain replicas which will look like "travel-sample:def_sourceairport (replica 1)"
                    if (key.equals(entry.getKey()) || entry.getKey().contains(key + " ")) {
                        Log.debug(entry.getKey() + ":" + entry.getValue());
                        result.put(entry.getKey(), entry.getValue());
                    } else {
                        Log.debug("Excluding:" + entry.getKey());
                    }
                }
            }
        }

        return result;
    }

    public static ServerOverview getOverview() throws Exception {

        String content = callSingleEndpoint(CouchbaseService.MANAGEMENT, "/pools/nodes");
        Gson gson = new GsonBuilder().serializeNulls().create();
        return gson.fromJson(content, ServerOverview.class);
    }

    public static BucketOverview getBucketOverview(String bucket) throws Exception {

        String content = callSingleEndpoint(CouchbaseService.MANAGEMENT, "/pools/default/buckets/" + bucket);
        Gson gson = new GsonBuilder().serializeNulls().create();
        return gson.fromJson(content, BucketOverview.class);
    }

    public static Permissions callWhoAmIEndpoint() throws Exception {
        String content = callSingleEndpoint(CouchbaseService.MANAGEMENT, "/whoami");
        Gson gson = new GsonBuilder().serializeNulls().create();
        return gson.fromJson(content, Permissions.class);
    }

    private static ConnectionAuthentication activeAuthentication() {
        ActiveCluster active = ActiveCluster.getInstance();
        ConnectionAuthentication authentication = active.getAuthentication();
        if (authentication == null) throw new IllegalStateException("Connect to a Couchbase cluster first.");
        return authentication;
    }

    private static String callSingleEndpoint(CouchbaseService service, String path) throws Exception {
        ConnectionAuthentication auth = activeAuthentication();
        String server = NSLookup.getServerURL(auth.clusterUrl()).getFirst();
        return callEndpoint(auth, true, service, path, server, null);
    }

    private static List<String> callAllEndpoints(CouchbaseService service, String path) {
        ConnectionAuthentication auth = activeAuthentication();
        List<String> servers = NSLookup.getServerURL(auth.clusterUrl());
        Log.debug("Servers Found:" + servers);
        List<CompletableFuture<String>> futureList = servers.parallelStream()
                .map(server -> CompletableFuture.supplyAsync(() -> {
                    try {
                        return callEndpoint(auth, true, service, path, server, null);
                    } catch (Exception e) {
                        return null;
                    }
                }))
                .collect(Collectors.toList());
        return futureList.stream().map(CompletableFuture::join).collect(Collectors.toList());
    }

    private static String callPostSingleEndpoint(CouchbaseService service, String path, String data) throws Exception {
        ConnectionAuthentication auth = activeAuthentication();
        String server = NSLookup.getServerURL(auth.clusterUrl()).getFirst();
        return callEndpoint(auth, false, service, path, server, data);
    }

    public static CompletableFuture<String> callFTS(boolean isScoped, String bucket, String scope, String indexName, String query) {
        ConnectionAuthentication auth = activeAuthentication();
        String server = ActiveCluster.searchNodes().getFirst();
        if (auth != activeAuthentication()) throw new IllegalStateException("The active Couchbase connection changed.");
        String path = isScoped
                ? "/api/bucket/" + bucket + "/scope/" + scope + "/index/" + indexName + "/query"
                : "/api/index/" + indexName + "/query";
        return CompletableFuture.supplyAsync(() -> {
            try {
                HttpURLConnection conn = setupConnection(auth, false, CouchbaseService.SEARCH, path, server, query);
                try {
                    return readResponse(conn);
                } finally {
                    conn.disconnect();
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, executor);
    }

    private static HttpURLConnection setupConnection(ConnectionAuthentication auth, boolean isGet, CouchbaseService service,
                                                     String path, String server, String data) throws Exception {
        boolean tls = auth.tlsEnabled();
        String urlContent = (tls ? "https://" : "http://") + server + ":" + service.endpoint(tls, path);
        URL url = java.net.URI.create(urlContent).toURL();

        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        if (conn instanceof HttpsURLConnection secure && !auth.hasTlsConfiguration()) {
            TrustManager[] trustAllCerts = new TrustManager[]{
                    new X509TrustManager() {
                        public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                            return new java.security.cert.X509Certificate[0];
                        }

                        public void checkClientTrusted(java.security.cert.X509Certificate[] certs, String authType) {
                        }

                        public void checkServerTrusted(java.security.cert.X509Certificate[] certs, String authType) {
                        }
                    }
            };
            SSLContext sc = SSLContext.getInstance("SSL");
            sc.init(null, trustAllCerts, new java.security.SecureRandom());
            secure.setSSLSocketFactory(sc.getSocketFactory());
        }
        try {
            conn.setRequestMethod(isGet ? "GET" : "POST");
            auth.configureRestConnection(conn);
            if (!isGet) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(data.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            return conn;
        } catch (Exception ex) {
            conn.disconnect();
            throw ex;
        }
    }

    private static String readResponse(HttpURLConnection conn) throws IOException {
        try (InputStream stream = (conn.getResponseCode() >= 400) ? conn.getErrorStream() : conn.getInputStream();
             BufferedReader in = new BufferedReader(new InputStreamReader(stream))) {

            StringBuilder content = new StringBuilder();
            String inputLine;

            while ((inputLine = in.readLine()) != null) {
                content.append(inputLine);
            }

            return content.toString();
        }
    }

    private static String callEndpoint(ConnectionAuthentication auth, boolean isGet, CouchbaseService service,
                                       String path, String server, String data) throws Exception {
        HttpURLConnection conn = setupConnection(auth, isGet, service, path, server, data);
        try {
            int status = conn.getResponseCode();
            if (status != 200) throw new IOException("HTTP error code: " + status);
            return readResponse(conn);
        } finally {
            conn.disconnect();
        }
    }

    private static final ExecutorService executor = Executors.newFixedThreadPool(10);

}
