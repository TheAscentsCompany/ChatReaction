package fr.chatrawjson;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class ChatJsonConsole {
    private static final String TARGET_TEXT = "Jeu de rapidit\u00e9";
    private static final String MESSAGE_START = "===== CHATRAWJSON MESSAGE BEGIN =====";
    private static final String MESSAGE_END = "===== CHATRAWJSON MESSAGE END =====";
    private static final String TOGGLE_MARKER = "===== CHATRAWJSON TOGGLE =====";
    private static final String TIMINGS_CONFIG_FILE = "chatrawjson-timings.properties";
    private static final String DICTIONARY_CONFIG_FILE = "chatrawjson-dictionary.txt";
    private static final int WEB_PORT = 18765;
    private static final int MAX_WEB_EVENTS = 80;
    private static final String[] TIMING_TYPES = {
            "default",
            "COPY_OR_WRITE",
            "CALCULATION",
            "SYMBOL_EQUATION",
            "UNSCRAMBLE_TEXT",
            "TEXT_GAP",
            "HOVER_TEXT",
            "CLICK_FAST",
            "CRAFT",
            "UNKNOWN_SPEED_GAME"
    };
    private static final long CHAT_CONTEXT_WINDOW_MS = 1000L;
    private static final long CHAT_BLOCK_IDLE_MS = 1000L;
    private static final int CHAT_CAPTURE_LINES_AFTER_HEADER = 3;
    private static final Pattern WRITE_TEXT_PATTERN = Pattern.compile("(?:ecris|\\u00e9cris|reecris|r\\u00e9\\u00e9cris|recopie|r\\u00e9copie)(?:\\s+le)?\\s+(?:text|texte|mot|message)?\\s*[-:]\\s*([^.,;!?]+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern QUOTED_TEXT_PATTERN = Pattern.compile("[\"'\\u201c\\u201d\\u00ab\\u00bb]([^\"'\\u201c\\u201d\\u00ab\\u00bb]+)[\"'\\u201c\\u201d\\u00ab\\u00bb]");
    private static final Pattern ANSWER_WAS_PATTERN = Pattern.compile("La r\\u00e9ponse \\u00e9tait\\s+([^.,;!?]+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CALCULATION_PATTERN = Pattern.compile("(-?\\d+)\\s*([+xX*/\\-])\\s*(-?\\d+)");
    private static final Pattern SYMBOL_EQUATION_LINE_PATTERN = Pattern.compile("(.+?)=\\s*(-?\\d+)");
    private static final AtomicBoolean CONSOLE_STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean FLUSH_SCHEDULED = new AtomicBoolean(false);
    private static final String ACTION_ONLY_PREFIX = "ACTION_CMD_ONLY:";
    private static final String CLICK_ACTION_PREFIX = "CLICK_EVENT:";

    private static volatile boolean enabled = true;
    private static long lastSpeedGameHeaderAt;
    private static int pendingPromptLines;
    private static StringBuilder pendingPromptText = new StringBuilder();
    private static StringBuilder pendingPromptJson = new StringBuilder();
    private static final Map<String, Long> knownSymbolValues = new HashMap<>();
    private static final List<WebEvent> webEvents = new ArrayList<>();
    private static long lastSymbolEquationAt;
    private static BufferedWriter writer;
    private static HttpServer webServer;
    private static URI webConsoleUri;

    private ChatJsonConsole() {
    }

    public static synchronized void writeChatLine(Object message, Object signature) {
        if (signature != null) {
            return;
        }

        writeGameLine(message, "CHAT", true);
    }

    public static synchronized void writeOverlayLine(Object message, String source) {
        writeGameLine(message, source, false);
    }

    private static synchronized void writeGameLine(Object message, String source, boolean requireSpeedGamePrefix) {
        try {
            if (!enabled) {
                return;
            }

            flushPendingPromptIfIdle();

            String json = componentToJson(message);
            String flatText = flattenText(json);
            boolean speedGameHeader = isSpeedGameHeader(flatText);
            if (speedGameHeader) {
                flushPendingPrompt();
                lastSpeedGameHeaderAt = System.currentTimeMillis();
                pendingPromptLines = 0;
                pendingPromptText = new StringBuilder();
                pendingPromptJson = new StringBuilder();
                schedulePendingFlush();
                return;
            }

            if (requireSpeedGamePrefix) {
                if (!isInChatSpeedGameContext()) {
                    return;
                }

                appendPendingPrompt(flatText, json);
                return;
            }

            String hoverText = extractHoverText(json);
            if (!requireSpeedGamePrefix && !looksLikeSpeedGamePrompt(flatText, hoverText)) {
                return;
            }

            Analysis analysis = analyze(flatText, hoverText, extractClickAction(json));
            if (analysis.ignore) {
                return;
            }

            writeAnalysis(source, analysis, flatText, hoverText, json);
        } catch (IOException exception) {
            ChatRawJsonLogger.LOGGER.error("Impossible d'ecrire le message de chat en JSON brut", exception);
        }
    }

    public static synchronized void toggleEnabled() {
        enabled = !enabled;
        showToggleMessage();

        try {
            startConsoleIfNeeded();
            writer.write(TOGGLE_MARKER);
            writer.newLine();
            writer.write("Chat Raw JSON " + (enabled ? "ACTIVE" : "INACTIF"));
            writer.newLine();
            writer.write("Touche: F8");
            writer.newLine();
            writer.write("Menu timings: F7");
            writer.newLine();
            writer.write(TOGGLE_MARKER);
            writer.newLine();
            writer.flush();
        } catch (IOException exception) {
            ChatRawJsonLogger.LOGGER.error("Impossible d'ecrire l'etat du toggle", exception);
        }
    }

    private static void showToggleMessage() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return;
        }

        String state = enabled ? "active" : "desactive";
        minecraft.player.displayClientMessage(Component.literal("ChatReaction " + state), true);
    }

    private static void startConsoleIfNeeded() throws IOException {
        if (!CONSOLE_STARTED.compareAndSet(false, true)) {
            return;
        }

        Path output = getOutputFile();
        Files.createDirectories(output.getParent());
        writer = Files.newBufferedWriter(
                output,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
        );

        startWebConsole(output);
    }

    private static void appendPendingPrompt(String flatText, String json) {
        if (pendingPromptText.length() > 0) {
            pendingPromptText.append('\n');
            pendingPromptJson.append('\n');
        }

        pendingPromptText.append(flatText);
        pendingPromptJson.append(json);
        pendingPromptLines++;
        if (pendingPromptLines >= CHAT_CAPTURE_LINES_AFTER_HEADER) {
            try {
                flushPendingPrompt();
            } catch (IOException exception) {
                ChatRawJsonLogger.LOGGER.error("Impossible de vider le bloc de consigne", exception);
            }
            return;
        }

        schedulePendingFlush();
    }

    private static void schedulePendingFlush() {
        if (!FLUSH_SCHEDULED.compareAndSet(false, true)) {
            return;
        }

        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(CHAT_BLOCK_IDLE_MS + 40L);
                synchronized (ChatJsonConsole.class) {
                    flushPendingPromptIfIdle();
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } catch (IOException exception) {
                ChatRawJsonLogger.LOGGER.error("Impossible de vider le bloc de consigne", exception);
            } finally {
                FLUSH_SCHEDULED.set(false);
                synchronized (ChatJsonConsole.class) {
                    if (pendingPromptText.length() > 0 && isInChatSpeedGameContext()) {
                        schedulePendingFlush();
                    }
                }
            }
        }, "ChatRawJsonPromptFlush");
        thread.setDaemon(true);
        thread.start();
    }

    private static void flushPendingPromptIfIdle() throws IOException {
        if (pendingPromptText.length() == 0) {
            return;
        }

        if (!isInChatSpeedGameContext()) {
            flushPendingPrompt();
        }
    }

    private static void flushPendingPrompt() throws IOException {
        if (pendingPromptText.length() == 0) {
            return;
        }

        String promptText = pendingPromptText.toString();
        String promptJson = pendingPromptJson.toString();
        pendingPromptText = new StringBuilder();
        pendingPromptJson = new StringBuilder();
        pendingPromptLines = 0;

        String hoverText = extractHoverText(promptJson);
        Analysis analysis = analyze(promptText, hoverText, extractClickAction(promptJson));
        if (!analysis.ignore) {
            writeAnalysis("CHAT_BLOCK", analysis, promptText, hoverText, promptJson);
        }
    }

    private static void writeAnalysis(String source, Analysis analysis, String flatText, String hoverText, String json) throws IOException {
        startConsoleIfNeeded();

        writer.write(MESSAGE_START);
        writer.newLine();
        writer.write("SOURCE: " + source);
        writer.newLine();
        writer.write("TYPE: " + analysis.type);
        writer.newLine();
        writer.write("STATUS: " + analysis.status);
        writer.newLine();
        Timing timing = getTiming(analysis.type);
        writer.write("MIN_MS: " + timing.minMs);
        writer.newLine();
        writer.write("MAX_MS: " + timing.maxMs);
        writer.newLine();
        if (!analysis.solution.isEmpty()) {
            writer.write("REPONSE: " + analysis.solution);
            writer.newLine();
            scheduleAutoSend(analysis.type, analysis.solution, timing);
        }
        if (analysis.proposals.size() > 1) {
            writer.write("PROPOSITIONS_TOTAL: " + analysis.proposals.size());
            writer.newLine();
        }
        writer.write("TEXTE_MINECRAFT:");
        writer.newLine();
        writer.write(flatText);
        writer.newLine();
        if (!hoverText.isEmpty()) {
            writer.write("TOOLTIP: " + hoverText);
            writer.newLine();
        }
        writer.write("RAW:");
        writer.newLine();
        writer.write(flatText);
        writer.newLine();
        writer.write("JSON_BRUT:");
        writer.newLine();
        writer.write(json);
        writer.newLine();
        writer.write(MESSAGE_END);
        writer.newLine();
        writer.flush();
        addWebEvent(source, analysis.type, analysis.status, analysis.solution, flatText, hoverText);

        scheduleAdditionalProposals(analysis.type, analysis.proposals);
    }

    private static Path getOutputFile() {
        return Paths.get("logs", "chat_raw_json.jsonl").toAbsolutePath();
    }

    private static Path getTimingsConfigFile() {
        return Paths.get("config", TIMINGS_CONFIG_FILE).toAbsolutePath();
    }

    public static void openTimingMenu() {
        Minecraft.getInstance().execute(() -> Minecraft.getInstance().setScreen(new TimingConfigScreen()));
    }

    private static Timing getTiming(String type) {
        Properties properties = loadTimingProperties();
        int minMs = readTimingValue(properties, type + ".minMs", readTimingValue(properties, "default.minMs", 1500));
        int maxMs = readTimingValue(properties, type + ".maxMs", readTimingValue(properties, "default.maxMs", 2800));
        return new Timing(minMs, maxMs);
    }

    private static Properties loadTimingProperties() {
        Properties properties = defaultTimingProperties();
        Path config = getTimingsConfigFile();

        try {
            Files.createDirectories(config.getParent());
            if (Files.notExists(config)) {
                try (java.io.Writer writer = Files.newBufferedWriter(config, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
                    properties.store(writer, "Chat Raw JSON timings in milliseconds. Edit while Minecraft is running; values are reloaded for each detected game.");
                }
                return properties;
            }

            try (java.io.Reader reader = Files.newBufferedReader(config, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
        } catch (IOException exception) {
            ChatRawJsonLogger.LOGGER.error("Impossible de charger la configuration des timings", exception);
        }

        return properties;
    }

    private static Properties defaultTimingProperties() {
        Properties properties = new Properties();
        properties.setProperty("default.minMs", "1800");
        properties.setProperty("default.maxMs", "2800");
        properties.setProperty("default.enabled", "true");
        properties.setProperty("COPY_OR_WRITE.minMs", "1800");
        properties.setProperty("COPY_OR_WRITE.maxMs", "2800");
        properties.setProperty("COPY_OR_WRITE.enabled", "true");
        properties.setProperty("CALCULATION.minMs", "1800");
        properties.setProperty("CALCULATION.maxMs", "2800");
        properties.setProperty("CALCULATION.enabled", "true");
        properties.setProperty("SYMBOL_EQUATION.minMs", "1800");
        properties.setProperty("SYMBOL_EQUATION.maxMs", "2800");
        properties.setProperty("SYMBOL_EQUATION.enabled", "true");
        properties.setProperty("UNSCRAMBLE_TEXT.minMs", "1800");
        properties.setProperty("UNSCRAMBLE_TEXT.maxMs", "2800");
        properties.setProperty("UNSCRAMBLE_TEXT.enabled", "true");
        properties.setProperty("TEXT_GAP.minMs", "1800");
        properties.setProperty("TEXT_GAP.maxMs", "2800");
        properties.setProperty("TEXT_GAP.enabled", "false");
        properties.setProperty("HOVER_TEXT.minMs", "1800");
        properties.setProperty("HOVER_TEXT.maxMs", "2800");
        properties.setProperty("HOVER_TEXT.enabled", "true");
        properties.setProperty("CLICK_FAST.minMs", "0");
        properties.setProperty("CLICK_FAST.maxMs", "250");
        properties.setProperty("CLICK_FAST.enabled", "true");
        properties.setProperty("CRAFT.minMs", "0");
        properties.setProperty("CRAFT.maxMs", "0");
        properties.setProperty("CRAFT.enabled", "false");
        properties.setProperty("UNKNOWN_SPEED_GAME.minMs", "1800");
        properties.setProperty("UNKNOWN_SPEED_GAME.maxMs", "2800");
        properties.setProperty("UNKNOWN_SPEED_GAME.enabled", "false");
        return properties;
    }

    private static boolean readEnabledValue(Properties properties, String type) {
        String value = properties.getProperty(type + ".enabled", properties.getProperty("default.enabled", "true"));
        return Boolean.parseBoolean(value.trim());
    }

    private static int readTimingValue(Properties properties, String key, int fallback) {
        String value = properties.getProperty(key);
        if (value == null) {
            return fallback;
        }

        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            ChatRawJsonLogger.LOGGER.warn("Timing invalide pour {}={}", key, value);
            return fallback;
        }
    }

    private static String componentToJson(Object message) {
        return Component.Serializer.toJson((Component) message);
    }

    private static void scheduleAutoSend(String type, String answer, Timing timing) throws IOException {
        if ("CLICK_FAST".equals(type) && answer.startsWith(CLICK_ACTION_PREFIX)) {
            if (!isAutoSendEnabled(type)) {
                return;
            }

            int delay = randomDelay(timing);
            writer.write("CLICK_ACTION_SCHEDULED_MS: " + delay);
            writer.newLine();
            scheduleClickAction(answer.substring(CLICK_ACTION_PREFIX.length()), delay);
            return;
        }

        if (!isSendableChatAnswer(type, answer)) {
            writer.write("AUTO_SEND_SKIPPED: " + skipAutoSendReason(type, answer));
            writer.newLine();
            return;
        }

        int delay = randomDelay(timing);
        writer.write("AUTO_SEND_SCHEDULED_MS: " + delay);
        writer.newLine();
        scheduleChatSend(type, answer, delay);
    }

    private static void scheduleChatSend(String type, String answer, long delayMs) {
        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(delayMs);
                sendChatAnswer(type, answer);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }, "ChatRawJsonAutoSend");
        thread.setDaemon(true);
        thread.start();
    }

    private static void scheduleClickAction(String encodedAction, long delayMs) {
        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(delayMs);
                runClickAction(encodedAction);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }, "ChatRawJsonClickAction");
        thread.setDaemon(true);
        thread.start();
    }

    private static void runClickAction(String encodedAction) {
        if (!enabled || !isAutoSendEnabled("CLICK_FAST")) {
            return;
        }

        Minecraft.getInstance().execute(() -> runClickActionOnClientThread(encodedAction));
    }

    private static void runClickActionOnClientThread(String encodedAction) {
        String[] parts = encodedAction.split(":", 2);
        if (parts.length != 2 || parts[1].isEmpty()) {
            logClickActionFailure(encodedAction, new IllegalArgumentException("Action clickEvent invalide"));
            return;
        }

        String action = parts[0].toLowerCase(Locale.ROOT);
        String value = parts[1];
        Minecraft minecraft = Minecraft.getInstance();
        try {
            if (minecraft.player == null || minecraft.player.connection == null) {
                logClickActionFailure(encodedAction, new IllegalStateException("Joueur ou connexion indisponible"));
                return;
            }

            if ("run_command".equals(action)) {
                sendCommandOrChat(value);
            } else if ("suggest_command".equals(action)) {
                if (minecraft.screen != null) {
                    minecraft.screen.onClose();
                }
                minecraft.setScreen(new net.minecraft.client.gui.screens.ChatScreen(value));
            } else if ("copy_to_clipboard".equals(action)) {
                minecraft.keyboardHandler.setClipboard(value);
            } else {
                logClickActionFailure(encodedAction, new IllegalArgumentException("Action non geree: " + action));
                return;
            }

            logClickActionSuccess(action, value);
        } catch (RuntimeException exception) {
            logClickActionFailure(encodedAction, exception);
        }
    }

    private static void sendCommandOrChat(String value) {
        Minecraft minecraft = Minecraft.getInstance();
        if (value.startsWith("/")) {
            minecraft.player.connection.sendCommand(value.substring(1));
        } else {
            minecraft.player.connection.sendChat(value);
        }
    }

    private static void sendChatAnswer(String type, String answer) {
        if (!isSendableChatAnswer(type, answer)) {
            return;
        }

        if (!enabled) {
            return;
        }

        Minecraft.getInstance().execute(() -> sendChatAnswerOnClientThread(type, answer));
    }

    private static void sendChatAnswerOnClientThread(String type, String answer) {
        if (!enabled) {
            return;
        }

        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player == null) {
                logAutoSendFailure(type, answer, new IllegalStateException("Joueur Minecraft indisponible"));
                return;
            }

            if (minecraft.player.connection == null) {
                logAutoSendFailure(type, answer, new IllegalStateException("Connexion Minecraft indisponible"));
                return;
            }

            minecraft.player.connection.sendChat(answer);
            logAutoSendSuccess(type, answer);
        } catch (RuntimeException exception) {
            logAutoSendFailure(type, answer, exception);
        }
    }

    private static boolean isSendableChatAnswer(String type, String answer) {
        return !answer.isEmpty()
                && isAutoSendEnabled(type)
                && !answer.startsWith(ACTION_ONLY_PREFIX)
                && !"CRAFT".equals(type)
                && !"CLICK_FAST".equals(type)
                && !"TEXT_GAP".equals(type)
                && !"UNKNOWN_SPEED_GAME".equals(type);
    }

    private static String skipAutoSendReason(String type, String answer) {
        if (answer.isEmpty()) {
            return "EMPTY_ANSWER";
        }
        if (!isAutoSendEnabled(type)) {
            return "DISABLED_FOR_TYPE_" + type;
        }
        if (answer.startsWith(ACTION_ONLY_PREFIX)) {
            return "ACTION_ONLY";
        }
        return "NOT_SENDABLE_TYPE_" + type;
    }

    private static boolean isAutoSendEnabled(String type) {
        return readEnabledValue(loadTimingProperties(), type);
    }

    private static int randomDelay(Timing timing) {
        int min = Math.max(0, timing.minMs);
        int max = Math.max(min, timing.maxMs);
        return min == max ? min : ThreadLocalRandom.current().nextInt(min, max + 1);
    }

    private static String flattenText(String json) {
        StringBuilder builder = new StringBuilder();
        try {
            appendText(JsonParser.parseString(json), builder);
        } catch (RuntimeException exception) {
            ChatRawJsonLogger.LOGGER.warn("JSON de chat illisible, texte brut utilise", exception);
            return json;
        }

        return builder.toString();
    }

    private static String extractHoverText(String json) {
        StringBuilder builder = new StringBuilder();

        for (String jsonLine : json.split("\\R+")) {
            String trimmed = jsonLine.trim();
            if (trimmed.isEmpty() || (!trimmed.startsWith("{") && !trimmed.startsWith("["))) {
                continue;
            }

            appendHoverTextSilently(trimmed, builder);
        }

        return builder.toString().trim();
    }

    private static void appendHoverTextSilently(String json, StringBuilder builder) {
        try {
            appendHoverText(JsonParser.parseString(json), builder);
        } catch (RuntimeException ignored) {
            // A captured chat block can contain partial/non-JSON lines; only valid component JSON matters here.
        }
    }

    private static String extractClickAction(String json) {
        for (String jsonLine : json.split("\\R+")) {
            String trimmed = jsonLine.trim();
            if (trimmed.isEmpty() || (!trimmed.startsWith("{") && !trimmed.startsWith("["))) {
                continue;
            }

            ClickAction action = findClickActionSilently(trimmed);
            if (action == null) {
                continue;
            }
            return action.action + ":" + action.value;
        }

        return "";
    }

    private static ClickAction findClickActionSilently(String json) {
        try {
            return findClickAction(JsonParser.parseString(json));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static ClickAction findClickAction(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        }

        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            for (JsonElement child : array) {
                ClickAction action = findClickAction(child);
                if (action != null) {
                    return action;
                }
            }
            return null;
        }

        if (!element.isJsonObject()) {
            return null;
        }

        JsonObject object = element.getAsJsonObject();
        JsonElement clickEvent = object.get("clickEvent");
        if (clickEvent != null && clickEvent.isJsonObject()) {
            JsonObject clickObject = clickEvent.getAsJsonObject();
            JsonElement action = clickObject.get("action");
            JsonElement value = clickObject.get("value");
            if (action != null && action.isJsonPrimitive() && value != null && value.isJsonPrimitive()) {
                return new ClickAction(action.getAsString(), value.getAsString());
            }
        }

        ClickAction extra = findClickAction(object.get("extra"));
        if (extra != null) {
            return extra;
        }
        return findClickAction(object.get("siblings"));
    }

    private static void appendText(JsonElement element, StringBuilder builder) {
        if (element == null || element.isJsonNull()) {
            return;
        }

        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            for (JsonElement child : array) {
                appendText(child, builder);
            }
            return;
        }

        if (!element.isJsonObject()) {
            return;
        }

        JsonObject object = element.getAsJsonObject();
        JsonElement text = object.get("text");
        if (text != null && text.isJsonPrimitive()) {
            builder.append(text.getAsString());
        }

        appendText(object.get("extra"), builder);
        appendText(object.get("siblings"), builder);
    }

    private static void appendHoverText(JsonElement element, StringBuilder builder) {
        if (element == null || element.isJsonNull()) {
            return;
        }

        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            for (JsonElement child : array) {
                appendHoverText(child, builder);
            }
            return;
        }

        if (!element.isJsonObject()) {
            return;
        }

        JsonObject object = element.getAsJsonObject();
        JsonElement hoverEvent = object.get("hoverEvent");
        if (hoverEvent != null && hoverEvent.isJsonObject()) {
            appendHoverEventText(hoverEvent.getAsJsonObject(), builder);
        }

        appendHoverText(object.get("extra"), builder);
        appendHoverText(object.get("siblings"), builder);
    }

    private static void appendHoverEventText(JsonObject hoverEvent, StringBuilder builder) {
        JsonElement contents = hoverEvent.get("contents");
        if (contents == null) {
            contents = hoverEvent.get("value");
        }

        if (contents == null || contents.isJsonNull()) {
            return;
        }

        int oldLength = builder.length();
        if (contents.isJsonPrimitive()) {
            builder.append(stripMinecraftFormatting(contents.getAsString()));
        } else {
            appendText(contents, builder);
        }

        if (builder.length() > oldLength) {
            builder.append(' ');
        }
    }

    private static Analysis analyze(String flatText, String hoverText, String clickAction) {
        String normalized = normalize(flatText);
        String normalizedHover = normalize(hoverText);

        if (isSpeedGameHeader(flatText)) {
            return Analysis.ignored("HEADER");
        }

        if (containsAny(normalized, "craft", "crafte", "fabrique", "fabriquer")) {
            return Analysis.info("CRAFT", "IDENTIFIED", extractCraftTarget(flatText));
        }

        Matcher answerWas = ANSWER_WAS_PATTERN.matcher(flatText);
        if (answerWas.find()) {
            return Analysis.ignored("RESULT");
        }

        if (containsAny(normalized, "felicitations a", "aucun gagnant")) {
            return Analysis.ignored("RESULT");
        }

        if (containsAny(normalized, "clique vite", "cliquer vite", "cliquez vite", "clic vite", "premier a cliquer", "premier a clic", "ici !")) {
            if (!clickAction.isEmpty()) {
                return Analysis.info("CLICK_FAST", "SOLVED", CLICK_ACTION_PREFIX + clickAction);
            }
            return Analysis.info("CLICK_FAST", "IDENTIFIED", ACTION_ONLY_PREFIX + " CLIQUER VITE");
        }

        if (isSymbolEquation(flatText)) {
            String result = solveSymbolEquation(flatText);
            return Analysis.info("SYMBOL_EQUATION", result.isEmpty() ? "NEEDS_MORE_LINES" : "SOLVED", result);
        }

        if (containsAny(normalized, "dechiffrez le texte", "dechiffre le texte", "dechiffrez", "dechiffre")) {
            List<String> results = solveUnscramble(flatText);
            return Analysis.info("UNSCRAMBLE_TEXT", results.isEmpty() ? "NEEDS_WORDLIST" : "SOLVED", results);
        }

        if (containsAny(normalized, "survole", "survoler", "tooltip", "infobulle", "passe ta souris")
                || containsAny(normalizedHover, "mot", "texte", "reponse", "ecris", "recopie")
                || !hoverText.isEmpty()) {
            String result = extractHoverAnswer(flatText, hoverText);
            return Analysis.info("HOVER_TEXT", result.isEmpty() ? "NEEDS_TOOLTIP_PATTERN" : "SOLVED", result);
        }

        if (containsAny(normalized, "calcule", "calcul", "combien font", "combien fait")) {
            String result = solveCalculation(flatText);
            return Analysis.info("CALCULATION", result.isEmpty() ? "NEEDS_PATTERN" : "SOLVED", result);
        }

        Matcher writeText = WRITE_TEXT_PATTERN.matcher(flatText);
        if (writeText.find()) {
            return Analysis.info("COPY_OR_WRITE", "SOLVED", cleanAnswer(writeText.group(1)));
        }

        if (containsAny(normalized, "recopie", "reecris", "reecrire", "ecris le text", "ecris le texte", "ecrire le texte")) {
            String quoted = extractQuotedText(flatText);
            return Analysis.info("COPY_OR_WRITE", quoted.isEmpty() ? "NEEDS_PATTERN" : "SOLVED", quoted);
        }

        if (containsAny(normalized, "texte a trou", "text a trou", "trou", "complete", "completer")) {
            return Analysis.info("TEXT_GAP", "IDENTIFIED_NEEDS_PATTERN", "");
        }

        return Analysis.info("UNKNOWN_SPEED_GAME", "NEEDS_PATTERN", "");
    }

    private static boolean isSymbolEquation(String flatText) {
        return flatText.contains("=")
                && (flatText.contains("\u2717")
                || flatText.contains("\u2716")
                || flatText.contains("\u274c")
                || flatText.contains("?")
                || flatText.contains("\u266a")
                || flatText.contains("\u2742")
                || normalize(flatText).contains("trouvez l'equation")
                || normalize(flatText).contains("trouvez l equation"));
    }

    private static String solveSymbolEquation(String flatText) {
        long now = System.currentTimeMillis();
        if (now - lastSymbolEquationAt > 5000L) {
            knownSymbolValues.clear();
        }
        lastSymbolEquationAt = now;

        String result = "";
        String[] lines = flatText.split("\\R+");
        for (String line : lines) {
            String solved = solveSymbolEquationLine(line.trim());
            if (!solved.isEmpty()) {
                result = solved;
            }
        }

        return result;
    }

    private static String solveSymbolEquationLine(String line) {
        Matcher matcher = SYMBOL_EQUATION_LINE_PATTERN.matcher(line);
        if (!matcher.find()) {
            return "";
        }

        String left = matcher.group(1).trim();
        long expected = Long.parseLong(matcher.group(2));
        String[] rawTerms = left.split("\\+");
        String[] terms = new String[rawTerms.length];
        for (int i = 0; i < rawTerms.length; i++) {
            terms[i] = rawTerms[i].trim();
        }

        if (terms.length == 0) {
            return "";
        }

        String unknown = "";
        long knownSum = 0L;
        int unknownCount = 0;
        boolean allSame = true;
        for (String term : terms) {
            if (!term.equals(terms[0])) {
                allSame = false;
            }

            Long known = knownSymbolValues.get(term);
            if (known == null) {
                unknown = term;
                unknownCount++;
            } else {
                knownSum += known;
            }
        }

        if (allSame && expected % terms.length == 0) {
            long value = expected / terms.length;
            knownSymbolValues.put(terms[0], value);
            return isTargetSymbol(terms[0]) ? Long.toString(value) : "";
        }

        if (unknownCount == 1) {
            long value = expected - knownSum;
            knownSymbolValues.put(unknown, value);
            return isTargetSymbol(unknown) ? Long.toString(value) : "";
        }

        return "";
    }

    private static boolean isTargetSymbol(String symbol) {
        String value = symbol.trim();
        return "\u2717".equals(value)
                || "\u2716".equals(value)
                || "\u274c".equals(value)
                || "?".equals(value)
                || "x".equalsIgnoreCase(value);
    }

    private static boolean looksLikeSpeedGamePrompt(String flatText, String hoverText) {
        String normalized = normalize(flatText);
        String normalizedHover = normalize(hoverText);
        return normalized.contains(normalize(TARGET_TEXT))
                || containsAny(normalized,
                "fabrique", "fabriquer", "craft", "crafte",
                "clique", "clic",
                "calcule", "calcul", "combien",
                "ecris", "reecris", "recopie",
                "texte a trou", "text a trou", "trou", "complete",
                "survole", "survoler", "tooltip", "infobulle", "souris")
                || containsAny(normalizedHover, "mot", "texte", "reponse", "ecris", "recopie");
    }

    private static boolean isInChatSpeedGameContext() {
        return System.currentTimeMillis() - lastSpeedGameHeaderAt <= CHAT_CONTEXT_WINDOW_MS;
    }

    private static boolean isSpeedGameHeader(String flatText) {
        String normalized = normalize(flatText);
        String normalizedTarget = normalize(TARGET_TEXT);
        return normalized.contains(normalizedTarget)
                || normalized.equals(normalizedTarget)
                || normalized.equals("\u300c" + normalizedTarget + "\u300d")
                || normalized.equals("[" + normalizedTarget + "]");
    }

    private static String solveCalculation(String flatText) {
        Matcher matcher = CALCULATION_PATTERN.matcher(flatText);
        if (!matcher.find()) {
            return "";
        }

        long left = Long.parseLong(matcher.group(1));
        long right = Long.parseLong(matcher.group(3));
        String operator = matcher.group(2);

        if ("+".equals(operator)) {
            return Long.toString(left + right);
        }
        if ("-".equals(operator)) {
            return Long.toString(left - right);
        }
        if ("*".equals(operator) || "x".equals(operator) || "X".equals(operator)) {
            return Long.toString(left * right);
        }
        if ("/".equals(operator)) {
            if (right == 0) {
                return "DIVISION_PAR_ZERO";
            }
            if (left % right == 0) {
                return Long.toString(left / right);
            }
            return Double.toString((double) left / (double) right);
        }

        return "";
    }

    private static List<String> solveUnscramble(String flatText) {
        List<String> results = new ArrayList<>();
        String scrambled = extractLastNonEmptyLine(flatText);
        if (scrambled.isEmpty()) {
            return results;
        }

        char uppercaseHint = firstUppercaseLetter(scrambled);
        String scrambledKey = sortedLetters(normalizeWord(scrambled));
        String normalizedScrambled = normalizeWord(scrambled);
        int expectedLength = normalizedScrambled.length();

        for (String candidate : loadDictionary()) {
            String cleanCandidate = candidate.trim();
            if (cleanCandidate.isEmpty() || cleanCandidate.startsWith("#")) {
                continue;
            }

            String normalizedCandidate = normalizeWord(cleanCandidate);
            if (normalizedCandidate.length() != expectedLength) {
                continue;
            }

            if (uppercaseHint != 0 && Character.toLowerCase(cleanCandidate.charAt(0)) != Character.toLowerCase(uppercaseHint)) {
                continue;
            }

            if (scrambledKey.equals(sortedLetters(normalizeWord(cleanCandidate)))) {
                results.add(cleanCandidate);
            }
        }

        return results;
    }

    private static void scheduleAdditionalProposals(String type, List<String> proposals) {
        if (proposals.size() <= 1) {
            return;
        }

        List<String> delayed = new ArrayList<>(proposals.subList(1, proposals.size()));
        Timing timing = getTiming(type);
        Thread thread = new Thread(() -> {
            for (String proposal : delayed) {
                long delay = randomDelay(timing);
                try {
                    Thread.sleep(delay);
                    synchronized (ChatJsonConsole.class) {
                        startConsoleIfNeeded();
                        writer.write("===== CHATRAWJSON PROPOSITION =====");
                        writer.newLine();
                        writer.write("TYPE: " + type);
                        writer.newLine();
                        writer.write("DELAY_MS: " + delay);
                        writer.newLine();
                        writer.write("REPONSE: " + proposal);
                        writer.newLine();
                        if (isSendableChatAnswer(type, proposal)) {
                            writer.write("AUTO_SEND_SCHEDULED_MS: 0");
                            writer.newLine();
                        }
                        writer.write("===== CHATRAWJSON PROPOSITION =====");
                        writer.newLine();
                        writer.flush();
                        addWebEvent("PROPOSITION", type, "DELAYED", proposal, "Proposition supplementaire", "");
                    }
                    sendChatAnswer(type, proposal);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (IOException exception) {
                    ChatRawJsonLogger.LOGGER.error("Impossible d'ecrire une proposition differee", exception);
                    return;
                }
            }
        }, "ChatRawJsonProposalQueue");
        thread.setDaemon(true);
        thread.start();
    }

    private static String extractLastNonEmptyLine(String text) {
        String[] lines = text.split("\\R+");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (!line.isEmpty() && !normalize(line).contains("dechiffre")) {
                return line;
            }
        }

        return "";
    }

    private static char firstUppercaseLetter(String text) {
        for (int i = 0; i < text.length(); i++) {
            char character = text.charAt(i);
            if (Character.isUpperCase(character)) {
                return character;
            }
        }

        return 0;
    }

    private static String sortedLetters(String value) {
        List<Character> letters = new ArrayList<>();
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (Character.isLetterOrDigit(character)) {
                letters.add(character);
            }
        }

        Collections.sort(letters);
        StringBuilder builder = new StringBuilder();
        for (Character letter : letters) {
            builder.append(letter.charValue());
        }
        return builder.toString();
    }

    private static String normalizeWord(String value) {
        return normalize(value).replace(" ", "");
    }

    private static List<String> loadDictionary() {
        Path wordFile = getDictionaryConfigFile();
        try {
            Files.createDirectories(wordFile.getParent());
            if (Files.notExists(wordFile)) {
                Files.write(wordFile, defaultDictionary(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            }

            return Files.readAllLines(wordFile, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            ChatRawJsonLogger.LOGGER.error("Impossible de charger le dictionnaire", exception);
            return defaultDictionary();
        }
    }

    private static Path getDictionaryConfigFile() {
        return Paths.get("config", DICTIONARY_CONFIG_FILE).toAbsolutePath();
    }

    private static List<String> defaultDictionary() {
        List<String> words = new ArrayList<>();
        words.add("# Dictionnaire utilise par UNSCRAMBLE_TEXT");
        words.add("# Filtrage: nombre de caracteres, premiere lettre majuscule, lettres proposees");
        words.add("# Ajoute un mot par ligne.");
        words.add("Lanterne");
        words.add("Livre");
        words.add("Pelle");
        words.add("Pioche");
        words.add("Hache");
        words.add("Epee");
        words.add("Torche");
        words.add("Bateau");
        words.add("Four");
        words.add("Coffre");
        return words;
    }

    private static String extractCraftTarget(String flatText) {
        Matcher matcher = Pattern.compile("(?:Fabrique|Fabriquer|Craft|Crafte)\\s*[-:]\\s*([^\\n]+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(flatText.replace('\u00a0', ' '));
        if (!matcher.find()) {
            return "";
        }

        return cleanAnswer(matcher.group(1));
    }

    private static String extractQuotedText(String flatText) {
        Matcher matcher = QUOTED_TEXT_PATTERN.matcher(flatText);
        if (!matcher.find()) {
            return "";
        }

        return cleanAnswer(matcher.group(1));
    }

    private static String extractHoverAnswer(String flatText, String hoverText) {
        String clean = cleanAnswer(stripMinecraftFormatting(hoverText));
        if (isUtilityTooltip(clean) || isProfileTooltip(clean)) {
            return "";
        }

        Matcher matcher = Pattern.compile("(?:recopie|ecris|\\u00e9cris|reponse|r\\u00e9ponse)\\s*[-:]\\s*(.+)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(clean);
        if (matcher.find()) {
            return cleanAnswer(matcher.group(1));
        }

        if (looksLikeHoverCopyPrompt(flatText)) {
            int dash = clean.lastIndexOf('-');
            if (dash >= 0 && dash + 1 < clean.length()) {
                return cleanAnswer(clean.substring(dash + 1));
            }
        }

        return "";
    }

    private static boolean isUtilityTooltip(String value) {
        String normalized = normalize(value);
        return normalized.isEmpty()
                || normalized.contains("utiliser la commande")
                || normalized.contains("executer la commande")
                || normalized.contains("click to run")
                || normalized.contains("run command")
                || normalized.contains("/meskits");
    }

    private static boolean isProfileTooltip(String value) {
        String normalized = normalize(value);
        return normalized.contains("rang")
                || normalized.contains("temps de jeu")
                || normalized.contains("temps d'invest")
                || normalized.contains("argent")
                || normalized.contains("farmpoints")
                || normalized.contains("niveaux d'ile")
                || normalized.contains("classement d'ile")
                || normalized.contains("voir toutes les infos");
    }

    private static boolean looksLikeHoverCopyPrompt(String flatText) {
        String normalized = normalize(flatText);
        return containsAny(normalized, "passe ta souris", "survole", "survoler", "tooltip", "infobulle")
                && containsAny(normalized, "recopie", "ecris", "texte", "mot");
    }

    private static String cleanAnswer(String answer) {
        return answer
                .replace("§8-", "-")
                .replace('\u00a0', ' ')
                .replaceAll("\\s+", " ")
                .replaceAll("\\s*(?:le plus rapidement possible|rapidement)$", "")
                .trim();
    }

    private static String stripMinecraftFormatting(String text) {
        return text.replaceAll("(?i)\\u00a7x(?:\\u00a7[0-9a-f]){6}", "").replaceAll("(?i)\\u00a7[0-9a-fk-or]", "");
    }

    private static boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)) {
                return true;
            }
        }

        return false;
    }

    private static String normalize(String text) {
        return text
                .replace('\u00a0', ' ')
                .toLowerCase(java.util.Locale.ROOT)
                .replace('\u00e9', 'e')
                .replace('\u00e8', 'e')
                .replace('\u00ea', 'e')
                .replace('\u00e0', 'a')
                .replace('\u00e7', 'c')
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static synchronized void logAutoSendSuccess(String type, String answer) {
        try {
            startConsoleIfNeeded();
            writer.write("AUTO_SEND_SENT: " + answer);
            writer.newLine();
            writer.write("AUTO_SEND_TYPE: " + type);
            writer.newLine();
            writer.flush();
        } catch (IOException exception) {
            ChatRawJsonLogger.LOGGER.error("Impossible d'ecrire l'etat de l'envoi automatique", exception);
        }
    }

    private static synchronized void logAutoSendFailure(String type, String answer, Exception exception) {
        try {
            startConsoleIfNeeded();
            writer.write("AUTO_SEND_FAILED: " + answer);
            writer.newLine();
            writer.write("AUTO_SEND_TYPE: " + type);
            writer.newLine();
            writer.write("AUTO_SEND_ERROR: " + exception.getClass().getSimpleName() + ": " + exception.getMessage());
            writer.newLine();
            writer.flush();
        } catch (IOException ioException) {
            ChatRawJsonLogger.LOGGER.error("Impossible d'ecrire l'echec de l'envoi automatique", ioException);
        }
        ChatRawJsonLogger.LOGGER.error("Impossible d'envoyer automatiquement la reponse de chat", exception);
    }

    private static synchronized void logClickActionSuccess(String action, String value) {
        try {
            startConsoleIfNeeded();
            writer.write("CLICK_ACTION_DONE: " + action + ":" + value);
            writer.newLine();
            writer.flush();
        } catch (IOException exception) {
            ChatRawJsonLogger.LOGGER.error("Impossible d'ecrire l'etat du clickEvent", exception);
        }
    }

    private static synchronized void logClickActionFailure(String encodedAction, Exception exception) {
        try {
            startConsoleIfNeeded();
            writer.write("CLICK_ACTION_FAILED: " + encodedAction);
            writer.newLine();
            writer.write("CLICK_ACTION_ERROR: " + exception.getClass().getSimpleName() + ": " + exception.getMessage());
            writer.newLine();
            writer.flush();
        } catch (IOException ioException) {
            ChatRawJsonLogger.LOGGER.error("Impossible d'ecrire l'echec du clickEvent", ioException);
        }
        ChatRawJsonLogger.LOGGER.error("Impossible d'executer le clickEvent", exception);
    }

    private static synchronized void startWebConsole(Path output) throws IOException {
        if (webServer != null) {
            openWebConsole();
            return;
        }

        webServer = HttpServer.create(new InetSocketAddress("127.0.0.1", WEB_PORT), 0);
        webServer.createContext("/", exchange -> sendWebResponse(exchange, "text/html; charset=utf-8", buildWebPage(output)));
        webServer.createContext("/api/log", exchange -> sendWebResponse(exchange, "text/plain; charset=utf-8", readLogFile(output)));
        webServer.createContext("/api/events", exchange -> sendWebResponse(exchange, "application/json; charset=utf-8", webEventsJson()));
        webServer.setExecutor(null);
        webServer.start();
        webConsoleUri = URI.create("http://127.0.0.1:" + WEB_PORT + "/");

        ChatRawJsonLogger.LOGGER.info("Chat Raw JSON web console: {}", webConsoleUri);
        openWebConsole();
    }

    private static void openWebConsole() {
        if (webConsoleUri == null) {
            return;
        }

        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(webConsoleUri);
            }
        } catch (IOException | RuntimeException exception) {
            ChatRawJsonLogger.LOGGER.warn("Impossible d'ouvrir automatiquement la page web {}", webConsoleUri, exception);
        }
    }

    private static String readLogFile(Path output) {
        try {
            if (Files.notExists(output)) {
                return "";
            }
            return Files.readString(output, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            ChatRawJsonLogger.LOGGER.error("Impossible de lire le log web", exception);
            return "Erreur de lecture du log: " + exception.getMessage();
        }
    }

    private static synchronized void addWebEvent(String source, String type, String status, String answer, String message, String hoverText) {
        webEvents.add(new WebEvent(System.currentTimeMillis(), source, type, status, answer, message, hoverText));
        while (webEvents.size() > MAX_WEB_EVENTS) {
            webEvents.remove(0);
        }
    }

    private static synchronized String webEventsJson() {
        JsonArray array = new JsonArray();
        for (WebEvent event : webEvents) {
            JsonObject object = new JsonObject();
            object.addProperty("time", event.time);
            object.addProperty("source", event.source);
            object.addProperty("type", event.type);
            object.addProperty("status", event.status);
            object.addProperty("answer", event.answer);
            object.addProperty("message", event.message);
            object.addProperty("hoverText", event.hoverText);
            array.add(object);
        }
        return array.toString();
    }

    private static void sendWebResponse(HttpExchange exchange, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static String buildWebPage(Path output) {
        String logPath = escapeHtml(output.toAbsolutePath().toString());
        return """
                <!doctype html>
                <html lang="fr">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>ChatReaction</title>
                <style>
                :root{color-scheme:dark;--bg:#101418;--panel:#171d23;--panel2:#11161c;--line:#2b3641;--text:#eef4f8;--muted:#9dafbd;--ok:#55d68b;--warn:#ffd166;--bad:#ff5c5c;--accent:#71ecfb;}
                *{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--text);font-family:Segoe UI,Arial,sans-serif;}
                header{display:flex;align-items:center;justify-content:space-between;gap:16px;padding:16px 20px;border-bottom:1px solid var(--line);background:#121820;position:sticky;top:0;z-index:1;}
                h1{font-size:18px;margin:0;font-weight:700}.meta{color:var(--muted);font-size:12px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.status{font-size:12px;color:var(--ok)}
                main{padding:16px 20px;display:grid;gap:14px}.toolbar{display:flex;gap:10px;align-items:center;flex-wrap:wrap}button{background:#22303b;color:var(--text);border:1px solid var(--line);border-radius:6px;padding:8px 12px;cursor:pointer}button:hover{border-color:var(--accent)}label{font-size:13px;color:var(--muted)}
                #events{display:grid;gap:10px}.event{background:var(--panel);border:1px solid var(--line);border-radius:8px;padding:12px}.event-head{display:flex;gap:8px;align-items:center;justify-content:space-between;margin-bottom:8px;flex-wrap:wrap}.tags{display:flex;gap:6px;flex-wrap:wrap}.tag{font-size:12px;color:var(--muted);border:1px solid var(--line);border-radius:999px;padding:3px 8px}.message{white-space:pre-wrap;overflow-wrap:anywhere;font:14px/1.5 Consolas,monospace;background:var(--panel2);border:1px solid var(--line);border-radius:6px;padding:10px}.answer-box{display:inline-block;border:2px solid var(--bad);border-radius:4px;padding:2px 6px;color:#fff;background:rgba(255,92,92,.12);font-weight:700}.answer-row{margin-top:8px;color:var(--muted);font-size:13px}.empty{color:var(--muted);padding:18px;border:1px dashed var(--line);border-radius:8px}
                details{background:var(--panel);border:1px solid var(--line);border-radius:8px;padding:10px}summary{cursor:pointer;color:var(--muted)}#log{margin-top:10px;max-height:420px;overflow:auto;white-space:pre-wrap;overflow-wrap:anywhere;font:12px/1.45 Consolas,monospace}.send{color:var(--accent)}.fail{color:var(--bad)}.type{color:var(--warn)}
                </style>
                </head>
                <body>
                <header><div><h1>ChatReaction</h1><div class="meta">__LOG_PATH__</div></div><div id="status" class="status">Connexion...</div></header>
                <main>
                <div class="toolbar"><button id="clear">Vider l'affichage</button><label><input id="follow" type="checkbox" checked> Suivre automatiquement</label></div>
                <section id="events"><div class="empty">En attente d'un jeu de rapidite...</div></section>
                <details><summary>Log brut</summary><pre id="log"></pre></details>
                </main>
                <script>
                const eventsEl=document.getElementById('events'),log=document.getElementById('log'),status=document.getElementById('status'),follow=document.getElementById('follow');let hidden=false;
                document.getElementById('clear').onclick=()=>{hidden=true;eventsEl.innerHTML='<div class="empty">Affichage vide.</div>';log.textContent='';};
                function esc(s){return String(s||'').replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));}
                function highlight(text,answer){text=String(text||'');answer=String(answer||'').trim();if(!answer)return esc(text);const idx=text.indexOf(answer);if(idx<0)return esc(text);return esc(text.slice(0,idx))+'<span class="answer-box">'+esc(answer)+'</span>'+esc(text.slice(idx+answer.length));}
                function colorLog(s){return esc(s).replace(/^(AUTO_SEND_FAILED.*|AUTO_SEND_ERROR.*)$/gm,'<span class="fail">$1</span>').replace(/^(AUTO_SEND_[^\\n]*)$/gm,'<span class="send">$1</span>').replace(/^(TYPE:.*)$/gm,'<span class="type">$1</span>');}
                function renderEvents(items){if(hidden)return;if(!items.length){eventsEl.innerHTML='<div class="empty">En attente d\\'un jeu de rapidite...</div>';return;}eventsEl.innerHTML=items.slice().reverse().map(e=>{const d=new Date(e.time);const answer=String(e.answer||'').trim();return '<article class="event"><div class="event-head"><div class="tags"><span class="tag">'+esc(e.source)+'</span><span class="tag">'+esc(e.type)+'</span><span class="tag">'+esc(e.status)+'</span></div><span class="tag">'+d.toLocaleTimeString()+'</span></div><div class="message">'+highlight(e.message,answer)+'</div>'+(e.hoverText?'<div class="answer-row">Tooltip: '+highlight(e.hoverText,answer)+'</div>':'')+(answer?'<div class="answer-row">Reponse: <span class="answer-box">'+esc(answer)+'</span></div>':'')+'</article>';}).join('');}
                async function tick(){try{const ts=Date.now();const er=await fetch('/api/events?ts='+ts,{cache:'no-store'});renderEvents(await er.json());const lr=await fetch('/api/log?ts='+ts,{cache:'no-store'});log.innerHTML=colorLog(await lr.text());status.textContent='En ligne - '+new Date().toLocaleTimeString();if(follow.checked)scrollTo(0,document.body.scrollHeight);}catch(e){status.textContent='Erreur de connexion';}}
                setInterval(tick,1000);tick();
                </script>
                </body>
                </html>
                """.replace("__LOG_PATH__", logPath);
    }

    private static String escapeHtml(String value) {
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static final class TimingConfigScreen extends Screen {
        private final Map<String, EditBox> timingFields = new HashMap<>();
        private final Map<String, Boolean> enabledValues = new HashMap<>();
        private String statusMessage = "";

        private TimingConfigScreen() {
            super(Component.literal("ChatReaction - Timings"));
        }

        @Override
        protected void init() {
            timingFields.clear();
            enabledValues.clear();
            Properties properties = loadTimingProperties();
            int tableWidth = 500;
            int left = Math.max(12, (this.width - tableWidth) / 2);
            int y = 44;

            for (String type : TIMING_TYPES) {
                EditBox minField = new EditBox(this.font, left + 190, y, 70, 20, Component.literal(type + " min"));
                minField.setValue(properties.getProperty(type + ".minMs", "1800"));
                minField.setFilter(TimingConfigScreen::isIntegerText);

                EditBox maxField = new EditBox(this.font, left + 270, y, 70, 20, Component.literal(type + " max"));
                maxField.setValue(properties.getProperty(type + ".maxMs", "2800"));
                maxField.setFilter(TimingConfigScreen::isIntegerText);

                enabledValues.put(type + ".enabled", readEnabledValue(properties, type));
                Button[] toggle = new Button[1];
                toggle[0] = Button.builder(enabledLabel(type), button -> {
                    String key = type + ".enabled";
                    enabledValues.put(key, !enabledValues.getOrDefault(key, Boolean.TRUE));
                    button.setMessage(enabledLabel(type));
                }).bounds(left + 350, y, 80, 20).build();

                timingFields.put(type + ".minMs", minField);
                timingFields.put(type + ".maxMs", maxField);
                addRenderableWidget(minField);
                addRenderableWidget(maxField);
                addRenderableWidget(toggle[0]);
                y += 24;
            }

            addRenderableWidget(Button.builder(Component.literal("Sauvegarder"), button -> saveConfig())
                    .bounds(left + 150, y + 8, 120, 20)
                    .build());
            addRenderableWidget(Button.builder(Component.literal("Fermer"), button -> onClose())
                    .bounds(left + 280, y + 8, 80, 20)
                    .build());
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            renderBackground(graphics, mouseX, mouseY, partialTick);
            int tableWidth = 500;
            int left = Math.max(12, (this.width - tableWidth) / 2);
            graphics.drawCenteredString(this.font, this.title, this.width / 2, 16, 0xFFFFFF);
            graphics.drawString(this.font, "Mode", left, 32, 0xA8B4C0);
            graphics.drawString(this.font, "Min ms", left + 190, 32, 0xA8B4C0);
            graphics.drawString(this.font, "Max ms", left + 270, 32, 0xA8B4C0);
            graphics.drawString(this.font, "Envoi", left + 350, 32, 0xA8B4C0);

            int y = 50;
            for (String type : TIMING_TYPES) {
                graphics.drawString(this.font, type, left, y, 0xEEF4F8);
                y += 24;
            }

            if (!statusMessage.isEmpty()) {
                graphics.drawCenteredString(this.font, statusMessage, this.width / 2, this.height - 22, 0x55D68B);
            }
            super.render(graphics, mouseX, mouseY, partialTick);
        }

        @Override
        public boolean isPauseScreen() {
            return false;
        }

        private void saveConfig() {
            Properties properties = loadTimingProperties();
            for (Map.Entry<String, EditBox> entry : timingFields.entrySet()) {
                String value = entry.getValue().getValue().trim();
                try {
                    Integer.parseInt(value);
                } catch (NumberFormatException exception) {
                    statusMessage = "Valeur invalide: " + entry.getKey();
                    return;
                }
                properties.setProperty(entry.getKey(), value);
            }
            for (Map.Entry<String, Boolean> entry : enabledValues.entrySet()) {
                properties.setProperty(entry.getKey(), Boolean.toString(entry.getValue()));
            }

            Path config = getTimingsConfigFile();
            try {
                Files.createDirectories(config.getParent());
                try (java.io.Writer writer = Files.newBufferedWriter(config, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
                    properties.store(writer, "Chat Raw JSON timings in milliseconds.");
                }
                statusMessage = "Configuration sauvegardee.";
            } catch (IOException exception) {
                ChatRawJsonLogger.LOGGER.error("Impossible de sauvegarder la configuration des timings", exception);
                statusMessage = "Erreur de sauvegarde.";
            }
        }

        private Component enabledLabel(String type) {
            boolean value = enabledValues.getOrDefault(type + ".enabled", Boolean.TRUE);
            return Component.literal(value ? "Oui" : "Non");
        }

        private static boolean isIntegerText(String value) {
            if (value.isEmpty()) {
                return true;
            }
            for (int i = 0; i < value.length(); i++) {
                if (!Character.isDigit(value.charAt(i))) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final class ChatRawJsonLogger {
        private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(ChatRawJsonMod.MOD_ID);
    }

    private static final class WebEvent {
        private final long time;
        private final String source;
        private final String type;
        private final String status;
        private final String answer;
        private final String message;
        private final String hoverText;

        private WebEvent(long time, String source, String type, String status, String answer, String message, String hoverText) {
            this.time = time;
            this.source = source;
            this.type = type;
            this.status = status;
            this.answer = answer;
            this.message = message;
            this.hoverText = hoverText;
        }
    }

    private static final class ClickAction {
        private final String action;
        private final String value;

        private ClickAction(String action, String value) {
            this.action = action;
            this.value = value;
        }
    }

    private static final class Analysis {
        private final String type;
        private final String status;
        private final String solution;
        private final List<String> proposals;
        private final boolean ignore;

        private Analysis(String type, String status, String solution, List<String> proposals, boolean ignore) {
            this.type = type;
            this.status = status;
            this.solution = solution;
            this.proposals = proposals;
            this.ignore = ignore;
        }

        private static Analysis info(String type, String status, String solution) {
            List<String> proposals = new ArrayList<>();
            if (!solution.isEmpty()) {
                proposals.add(solution);
            }
            return new Analysis(type, status, solution, proposals, false);
        }

        private static Analysis info(String type, String status, List<String> proposals) {
            String first = proposals.isEmpty() ? "" : proposals.get(0);
            return new Analysis(type, status, first, proposals, false);
        }

        private static Analysis ignored(String type) {
            return new Analysis(type, "IGNORED", "", new ArrayList<>(), true);
        }
    }

    private static final class Timing {
        private final int minMs;
        private final int maxMs;

        private Timing(int minMs, int maxMs) {
            this.minMs = minMs;
            this.maxMs = maxMs;
        }
    }
}
