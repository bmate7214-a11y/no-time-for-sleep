package com.mrnpc120.kitbot;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Keeps the Discord bot shown as online. It connects to the Discord gateway without any intents.
 * Orders are still read over the REST API. Made by MRNPC_120.
 */
final class DiscordPresence implements WebSocket.Listener {
    private final String token;
    private final HttpClient http;
    private final Consumer<String> onFatal;
    private final ScheduledExecutorService pool = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "kit-bot-presence");
        t.setDaemon(true);
        return t;
    });
    private final StringBuilder buffer = new StringBuilder();
    private volatile boolean running;
    private volatile WebSocket socket;
    private volatile Integer sequence;
    private ScheduledFuture<?> heartbeat;
    private CompletableFuture<?> sendChain = CompletableFuture.completedFuture(null);

    DiscordPresence(String token, HttpClient http, Consumer<String> onFatal) {
        this.token = token;
        this.http = http;
        this.onFatal = onFatal;
    }

    void start() {
        running = true;
        connect();
    }

    void stop() {
        running = false;
        stopHeartbeat();
        WebSocket s = socket;
        if (s != null) s.abort();
        pool.shutdownNow();
    }

    private void connect() {
        if (!running) return;
        http.newWebSocketBuilder()
            .buildAsync(URI.create("wss://gateway.discord.gg/?v=10&encoding=json"), this)
            .whenComplete((ws, error) -> {
                if (error != null) retry();
            });
    }

    private void retry() {
        if (!running) return;
        try {
            pool.schedule(this::connect, 15, TimeUnit.SECONDS);
        } catch (RejectedExecutionException ignored) {}
    }

    private synchronized void send(WebSocket ws, String text) {
        sendChain = sendChain.handle((a, b) -> null).thenCompose(x -> ws.sendText(text, true));
    }

    private void stopHeartbeat() {
        ScheduledFuture<?> h = heartbeat;
        if (h != null) h.cancel(false);
    }

    private String heartbeatJson() {
        JsonObject o = new JsonObject();
        o.addProperty("op", 1);
        Integer s = sequence;
        if (s == null) o.add("d", JsonNull.INSTANCE);
        else o.addProperty("d", s);
        return o.toString();
    }

    private void identify(WebSocket ws) {
        JsonObject properties = new JsonObject();
        properties.addProperty("os", "linux");
        properties.addProperty("browser", "kit-bot");
        properties.addProperty("device", "kit-bot");

        JsonObject activity = new JsonObject();
        activity.addProperty("name", "!kit orders");
        activity.addProperty("type", 3); // Watching
        com.google.gson.JsonArray activities = new com.google.gson.JsonArray();
        activities.add(activity);
        JsonObject presence = new JsonObject();
        presence.addProperty("status", "online");
        presence.addProperty("afk", false);
        presence.add("activities", activities);

        JsonObject d = new JsonObject();
        d.addProperty("token", token);
        d.addProperty("intents", 0);
        d.add("properties", properties);
        d.add("presence", presence);

        JsonObject o = new JsonObject();
        o.addProperty("op", 2);
        o.add("d", d);
        send(ws, o.toString());
    }

    private void handle(WebSocket ws, String text) {
        JsonObject o = JsonParser.parseString(text).getAsJsonObject();
        if (o.has("s") && !o.get("s").isJsonNull()) sequence = o.get("s").getAsInt();
        int op = o.get("op").getAsInt();
        switch (op) {
            case 10 -> {
                long interval = o.getAsJsonObject("d").get("heartbeat_interval").getAsLong();
                stopHeartbeat();
                try {
                    heartbeat = pool.scheduleAtFixedRate(() -> send(ws, heartbeatJson()),
                        (long) (interval * Math.random()), interval, TimeUnit.MILLISECONDS);
                } catch (RejectedExecutionException ignored) {}
                identify(ws);
            }
            case 1 -> send(ws, heartbeatJson());
            case 7, 9 -> ws.sendClose(4000, "reconnect");
            default -> {}
        }
    }

    @Override
    public void onOpen(WebSocket webSocket) {
        socket = webSocket;
        sequence = null;
        webSocket.request(1);
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        buffer.append(data);
        if (last) {
            String text = buffer.toString();
            buffer.setLength(0);
            try {
                handle(webSocket, text);
            } catch (RuntimeException e) {
                KitBotAddon.LOG.warn("Discord presence: could not read a gateway message: {}", e.getMessage());
            }
        }
        webSocket.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        stopHeartbeat();
        if (statusCode == 4004 || statusCode == 4013 || statusCode == 4014) {
            running = false;
            onFatal.accept("Discord refused the bot connection (code " + statusCode + "). Check the bot-token.");
        } else {
            retry();
        }
        return null;
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        stopHeartbeat();
        retry();
    }
}
