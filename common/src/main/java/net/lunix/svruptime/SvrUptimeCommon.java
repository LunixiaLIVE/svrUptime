package net.lunix.svruptime;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.Permissions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class SvrUptimeCommon {

    public static final Logger LOGGER = LoggerFactory.getLogger("svrUptime");

    private static final long TICKS_PER_SECOND    = 20L;
    private static final long TICKS_PER_DAY       = 24000L;
    private static final long EVENING_TICK        = 12000L;

    // Minecraft calendar: a clean 30-day month and 360-day year, so every unit
    // divides the one above it exactly and a remainder can never reach 12 months.
    private static final long DAYS_PER_MONTH      = 30L;
    private static final long DAYS_PER_YEAR       = 360L;
    private static final long DAYS_PER_DECADE     = 3600L;
    private static final long DAYS_PER_CENTURY    = 36000L;
    private static final long DAYS_PER_MILLENNIUM = 360000L;

    private static final long SECONDS_PER_HOUR    = 3600L;
    private static final long SECONDS_PER_DAY     = 86400L;
    private static final long SECONDS_PER_YEAR    = SECONDS_PER_DAY * 365L;
    // Twelve months to the year by definition (30.4167 days each). A flat 30-day
    // month does not divide a 365-day year, which let the cascade leave a
    // 12-month remainder ("1 Year, 12 Months") instead of rolling up.
    private static final long SECONDS_PER_MONTH   = SECONDS_PER_YEAR / 12L;
    private static final long SECONDS_PER_DECADE  = SECONDS_PER_YEAR * 10L;

    // -------------------------------------------------------------------------
    // Unit ladders
    //
    // Both are ordered smallest to largest; ordinal position drives the cascade,
    // and a query names the largest unit it wants rolled up into. Every size is
    // held in ticks, so both views cascade over the same raw number and bottom
    // out in the same place.
    // -------------------------------------------------------------------------

    public enum McUnit {
        TICKS    ("ticks",     "Tick",       "Ticks",     1L),
        DAYS     ("days",      "Day",        "Days",      TICKS_PER_DAY),
        MONTHS   ("months",    "Month",      "Months",    TICKS_PER_DAY * DAYS_PER_MONTH),
        YEARS    ("years",     "Year",       "Years",     TICKS_PER_DAY * DAYS_PER_YEAR),
        DECADES  ("decades",   "Decade",     "Decades",   TICKS_PER_DAY * DAYS_PER_DECADE),
        CENTURIES("centuries", "Century",    "Centuries", TICKS_PER_DAY * DAYS_PER_CENTURY),
        MILLENNIA("millennia", "Millennium", "Millennia", TICKS_PER_DAY * DAYS_PER_MILLENNIUM);

        public final String id, singular, plural;
        public final long ticks;

        McUnit(String id, String singular, String plural, long ticks) {
            this.id = id; this.singular = singular; this.plural = plural; this.ticks = ticks;
        }
    }

    public enum RealUnit {
        TICKS  ("ticks",   "Tick",   "Ticks",   1L),
        SECONDS("seconds", "Second", "Seconds", TICKS_PER_SECOND),
        MINUTES("minutes", "Minute", "Minutes", TICKS_PER_SECOND * 60L),
        HOURS  ("hours",   "Hour",   "Hours",   TICKS_PER_SECOND * SECONDS_PER_HOUR),
        DAYS   ("days",    "Day",    "Days",    TICKS_PER_SECOND * SECONDS_PER_DAY),
        MONTHS ("months",  "Month",  "Months",  TICKS_PER_SECOND * SECONDS_PER_MONTH),
        YEARS  ("years",   "Year",   "Years",   TICKS_PER_SECOND * SECONDS_PER_YEAR),
        DECADES("decades", "Decade", "Decades", TICKS_PER_SECOND * SECONDS_PER_DECADE);

        public final String id, singular, plural;
        public final long ticks;

        RealUnit(String id, String singular, String plural, long ticks) {
            this.id = id; this.singular = singular; this.plural = plural; this.ticks = ticks;
        }

        // The legacy "/uptime query <unit>" form names a Minecraft unit but caps
        // both views. Centuries and millennia have no real-time counterpart, so
        // they clamp to the largest real unit there is.
        static RealUnit clampFrom(McUnit unit) {
            for (RealUnit candidate : values())
                if (candidate.id.equals(unit.id)) return candidate;
            return DECADES;
        }
    }

    // Defaults. The morning and evening messages are written by server owners
    // and keep their § color codes.
    private static boolean broadcastEnabled      = true;
    private static boolean morningMessageEnabled = true;
    private static boolean eveningMessageEnabled = true;
    private static String  morningMessage        = "§6☀ A new day has begun.";
    private static String  eveningMessage        = "§9☾ The night has come.";

    // Whether the Real Time view counts the time sleeping fast-forwarded through.
    //
    // Sleeping fast-forwards the world clock to dawn: roughly ten minutes of
    // world time passes in about five seconds of real time, and the ticks in
    // between never execute. Nothing about the server pauses (it keeps ticking
    // at 20 TPS throughout), so that stretch is world time the server never spent.
    //
    // On:  Real Time counts the fast-forwarded stretch, converting from the same
    //      day/night clock as Minecraft Time, so the two views always agree. It
    //      answers "how much world time has this world been through".
    // Off: Real Time counts only executed ticks, answering "how many real seconds
    //      has this server actually spent". It stops lining up with the Minecraft
    //      Time above it, by design.
    private static boolean realTimeIncludesSleep = true;

    // Only trigger-edge state is held between ticks. Every displayed figure is
    // derived from the live tick count at the moment it is asked for.
    private static long lastBroadcastDay = -1L;
    private static long lastEveningDay   = -1L;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    // Config directory supplied by the active loader (Fabric/NeoForge) at init.
    private static Path configDir;

    public static void init(Path cfgDir) {
        configDir = cfgDir;
        loadConfig();
        saveConfig();
    }

    // Statics outlive the server in singleplayer, so the next world opened must
    // not inherit this one's trigger state.
    public static void onServerStopped() {
        lastBroadcastDay = -1L;
        lastEveningDay   = -1L;
    }

    // -------------------------------------------------------------------------
    // Commands: the platform entrypoint registers its native command event and
    // forwards the dispatcher here.
    // -------------------------------------------------------------------------

    public static void registerCommands(
            com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher) {

        // /uptime query: both views, nothing capped.
        var query = Commands.literal("query")
            .executes(ctx -> queryBoth(ctx.getSource(), McUnit.MILLENNIA, RealUnit.DECADES));

        // /uptime query <unit>: legacy form, kept from 1.2.6. Caps both views.
        for (McUnit unit : McUnit.values()) {
            query.then(Commands.literal(unit.id)
                .executes(ctx -> queryBoth(ctx.getSource(), unit, RealUnit.clampFrom(unit))));
        }

        // /uptime query gametime [unit]: Minecraft Time only.
        var gametime = Commands.literal("gametime")
            .executes(ctx -> queryMinecraft(ctx.getSource(), McUnit.MILLENNIA));
        for (McUnit unit : McUnit.values()) {
            gametime.then(Commands.literal(unit.id)
                .executes(ctx -> queryMinecraft(ctx.getSource(), unit)));
        }

        // /uptime query realtime [unit]: Real Time only.
        var realtime = Commands.literal("realtime")
            .executes(ctx -> queryReal(ctx.getSource(), RealUnit.DECADES));
        for (RealUnit unit : RealUnit.values()) {
            realtime.then(Commands.literal(unit.id)
                .executes(ctx -> queryReal(ctx.getSource(), unit)));
        }

        query.then(gametime).then(realtime);

        var admin = Commands.literal("admin")
            .requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
            .then(toggle("broadcast", "Broadcast",       v -> broadcastEnabled      = v))
            .then(toggle("morning",   "Morning message", v -> morningMessageEnabled = v))
            .then(toggle("evening",   "Evening message", v -> eveningMessageEnabled = v))
            .then(Commands.literal("sleeptime")
                .then(Commands.literal("enable") .executes(ctx -> setSleepTime(ctx.getSource(), true)))
                .then(Commands.literal("disable").executes(ctx -> setSleepTime(ctx.getSource(), false))))
            .then(Commands.literal("reload").executes(ctx -> reloadConfig(ctx.getSource())))
            .then(Commands.literal("status").executes(ctx -> adminStatus(ctx.getSource())));

        var rootNode = dispatcher.register(Commands.literal("uptime")
            .then(query)
            .then(Commands.literal("help").executes(ctx -> showHelp(ctx.getSource())))
            .then(admin)
        );
        dispatcher.register(Commands.literal("ut").redirect(rootNode));
    }

    // "<name> enable|disable": sets one boolean setting, saves, and confirms.
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> toggle(
            String name, String label, java.util.function.Consumer<Boolean> setter) {
        return Commands.literal(name)
            .then(Commands.literal("enable") .executes(ctx -> setToggle(ctx.getSource(), label, setter, true)))
            .then(Commands.literal("disable").executes(ctx -> setToggle(ctx.getSource(), label, setter, false)));
    }

    // -------------------------------------------------------------------------
    // Command handlers
    // -------------------------------------------------------------------------

    private static int queryBoth(CommandSourceStack source, McUnit mcLargest, RealUnit realLargest) {
        MinecraftServer server = source.getServer();
        buildUptimeLines(currentTicks(server), realTicks(server), mcLargest, realLargest)
            .forEach(source::sendSystemMessage);
        return 1;
    }

    private static int queryMinecraft(CommandSourceStack source, McUnit largestUnit) {
        source.sendSystemMessage(header("Server Uptime"));
        buildMcLines(currentTicks(source.getServer()), largestUnit)
            .forEach(source::sendSystemMessage);
        return 1;
    }

    private static int queryReal(CommandSourceStack source, RealUnit largestUnit) {
        source.sendSystemMessage(header("Server Uptime"));
        buildRealTimeLines(realTicks(source.getServer()), largestUnit)
            .forEach(source::sendSystemMessage);
        return 1;
    }

    private static int showHelp(CommandSourceStack source) {
        source.sendSystemMessage(header("svrUptime Help"));
        source.sendSystemMessage(helpLine("/uptime query [unit]", "Show both clocks (optional: largest unit to display)"));
        source.sendSystemMessage(helpLine("/uptime query gametime [unit]", "Minecraft Time only"));
        source.sendSystemMessage(helpLine("/uptime query realtime [unit]", "Real Time only"));
        source.sendSystemMessage(gray("  Minecraft units: ticks, days, months, years, decades, centuries, millennia"));
        source.sendSystemMessage(gray("  Real units: ticks, seconds, minutes, hours, days, months, years, decades"));
        source.sendSystemMessage(helpLine("/uptime help", "Show this help message"));
        if (source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            source.sendSystemMessage(text("--- Admin ---", ChatFormatting.RED));
            source.sendSystemMessage(helpLine("/uptime admin broadcast enable|disable", "Toggle the daily uptime broadcast"));
            source.sendSystemMessage(helpLine("/uptime admin morning enable|disable", "Toggle the morning message"));
            source.sendSystemMessage(helpLine("/uptime admin evening enable|disable", "Toggle the evening message"));
            source.sendSystemMessage(helpLine("/uptime admin sleeptime enable|disable", "Count time that sleeping fast-forwarded through"));
            source.sendSystemMessage(gray("  Enabled: world time. Disabled: actual server runtime."));
            source.sendSystemMessage(helpLine("/uptime admin reload", "Reload the config file"));
            source.sendSystemMessage(helpLine("/uptime admin status", "Show current settings"));
        }
        return 1;
    }

    private static int adminStatus(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        long clockTicks = currentTicks(server);
        long gameTicks  = currentGameTicks(server);
        long realDays   = realTicks(server) / TICKS_PER_SECOND / SECONDS_PER_DAY;

        source.sendSystemMessage(header("svrUptime Status"));
        source.sendSystemMessage(statusLine("Broadcast: ",        enabled(broadcastEnabled)));
        source.sendSystemMessage(statusLine("Morning Message: ",  enabled(morningMessageEnabled)));
        source.sendSystemMessage(statusLine("Evening Message: ",  enabled(eveningMessageEnabled)));
        source.sendSystemMessage(statusLine("Count Sleep Time: ", enabled(realTimeIncludesSleep)));
        source.sendSystemMessage(statusLine("World Clock Ticks: ",     number(clockTicks)));
        source.sendSystemMessage(statusLine("Executed Ticks: ",        number(gameTicks)));
        source.sendSystemMessage(statusLine("Fast-Forwarded Ticks: ",  number(clockTicks - gameTicks)));
        source.sendSystemMessage(statusLine("Real Days Elapsed: ",     number(realDays)));
        return 1;
    }

    private static int setToggle(CommandSourceStack source, String label,
                                 java.util.function.Consumer<Boolean> setter, boolean enabling) {
        setter.accept(enabling);
        saveConfig();
        source.sendSystemMessage(enabling
            ? text(label + " enabled.", ChatFormatting.GREEN)
            : text(label + " disabled.", ChatFormatting.RED));
        return 1;
    }

    private static int setSleepTime(CommandSourceStack source, boolean enabling) {
        realTimeIncludesSleep = enabling;
        saveConfig();
        source.sendSystemMessage(enabling
            ? text("Real Time now counts the time sleeping fast-forwarded through (world time).", ChatFormatting.GREEN)
            : text("Real Time now counts only executed time (actual server runtime).", ChatFormatting.RED));
        return 1;
    }

    private static int reloadConfig(CommandSourceStack source) {
        if (loadConfig()) {
            source.sendSystemMessage(text("svrUptime config reloaded.", ChatFormatting.GREEN));
        } else {
            source.sendSystemMessage(text("Could not read svruptime.json. It was kept as a .bad file and the settings were not changed. See the server log.", ChatFormatting.RED));
        }
        return 1;
    }

    // -------------------------------------------------------------------------
    // Tick / day & evening detection, called each server tick by the platform
    // -------------------------------------------------------------------------

    public static void onServerTick(MinecraftServer server) {
        if (server.overworld() == null) return;

        long dayTime    = currentTicks(server);
        long currentDay = dayTime / TICKS_PER_DAY;
        long timeOfDay  = dayTime % TICKS_PER_DAY;

        // First tick, or the clock was set back (/time set <number>): start
        // counting from here without firing messages for already-passed events.
        if (lastBroadcastDay < 0 || currentDay < lastBroadcastDay) {
            lastBroadcastDay = currentDay;
            lastEveningDay   = (timeOfDay >= EVENING_TICK) ? currentDay : currentDay - 1;
            return;
        }

        // New day: uptime broadcast + morning message.
        if (currentDay > lastBroadcastDay) {
            lastBroadcastDay = currentDay;
            broadcastUptime(server);
        }

        // Evening: fires once per day when time crosses 12000.
        if (timeOfDay >= EVENING_TICK && lastEveningDay < currentDay) {
            lastEveningDay = currentDay;
            broadcastEvening(server);
        }
    }

    // -------------------------------------------------------------------------
    // Broadcasts
    // -------------------------------------------------------------------------

    private static void broadcastUptime(MinecraftServer server) {
        if (broadcastEnabled) {
            buildUptimeLines(currentTicks(server), realTicks(server),
                             McUnit.MILLENNIA, RealUnit.DECADES).forEach(line ->
                server.getPlayerList().getPlayers().forEach(p -> p.sendSystemMessage(line))
            );
        }
        if (morningMessageEnabled) {
            Component msg = Component.literal(morningMessage);
            server.getPlayerList().getPlayers().forEach(p -> p.sendSystemMessage(msg));
        }
    }

    private static void broadcastEvening(MinecraftServer server) {
        if (!eveningMessageEnabled) return;
        Component msg = Component.literal(eveningMessage);
        server.getPlayerList().getPlayers().forEach(p -> p.sendSystemMessage(msg));
    }

    // -------------------------------------------------------------------------
    // Clocks
    //
    // Two are available and they mean different things. Minecraft Time always
    // uses the day/night clock; the Real Time view picks between them according
    // to the sleeptime setting.
    // -------------------------------------------------------------------------

    // Overworld day/night clock, in ticks. Sleeping advances this clock past the
    // night it skipped, so a day count taken from it matches the sunrises players
    // actually saw. Persisted as SavedData, so it survives a restart, and
    // /time set day|noon|night|midnight only ever move it forward. A raw
    // /time set <number> is the one thing that can rewind it.
    private static long currentTicks(MinecraftServer server) {
        var world = server.overworld();
        return world == null ? 0L : world.getOverworldClockTime();
    }

    // Ticks the server has actually executed, persisted in level.dat. Sleeping
    // executes no extra ticks (it fast-forwards the clock above), so this never
    // counts a night that was slept through. That makes it the honest basis for a
    // wall-clock reading and a poor one for a day count.
    private static long currentGameTicks(MinecraftServer server) {
        var world = server.overworld();
        return world == null ? 0L : world.getGameTime();
    }

    // Whichever clock the Real Time view is currently converting from.
    private static long realTicks(MinecraftServer server) {
        return realTimeIncludesSleep ? currentTicks(server) : currentGameTicks(server);
    }

    // -------------------------------------------------------------------------
    // Rendering: all figures are converted on the fly from the live tick count.
    // The whole job is a handful of divisions, so there is nothing worth holding
    // between calls, and every reading is current to the tick.
    // -------------------------------------------------------------------------

    private static List<Component> buildUptimeLines(long mcTicks, long realTicks,
                                                    McUnit mcLargest, RealUnit realLargest) {
        List<Component> lines = new ArrayList<>();
        lines.add(header("Server Uptime"));
        lines.addAll(buildMcLines(mcTicks, mcLargest));
        lines.addAll(buildRealTimeLines(realTicks, realLargest));
        return lines;
    }

    private static List<Component> buildMcLines(long totalTicks, McUnit largestUnit) {
        List<Component> lines = new ArrayList<>();
        lines.add(text("- Minecraft Time", ChatFormatting.GREEN));

        McUnit[] ladder = McUnit.values();
        long remaining  = totalTicks;

        for (int i = largestUnit.ordinal(); i >= 0; i--) {
            McUnit unit = ladder[i];
            long count  = remaining / unit.ticks;
            remaining  %= unit.ticks;

            // Elapsed time, like Real Time: a new world has run 0 days, and a
            // unit is only shown once it reaches 1.
            if (count > 0)
                lines.add(text("  " + count + " " + plural(count, unit.singular, unit.plural), ChatFormatting.YELLOW));
        }

        // Nothing reached a whole unit, so say so in the smallest one there is.
        if (lines.size() == 1)
            lines.add(text("  0 " + McUnit.TICKS.plural, ChatFormatting.YELLOW));

        return lines;
    }

    private static List<Component> buildRealTimeLines(long totalTicks, RealUnit largestUnit) {
        List<Component> lines = new ArrayList<>();
        lines.add(text("- Real Time", ChatFormatting.LIGHT_PURPLE));

        RealUnit[] ladder = RealUnit.values();
        long remaining    = totalTicks;

        for (int i = largestUnit.ordinal(); i >= 0; i--) {
            RealUnit unit = ladder[i];
            long count    = remaining / unit.ticks;
            remaining    %= unit.ticks;

            if (count > 0)
                lines.add(text("  " + count + " " + plural(count, unit.singular, unit.plural), ChatFormatting.AQUA));
        }

        // Nothing reached a whole unit, so say so in the smallest one there is.
        if (lines.size() == 1)
            lines.add(text("  0 " + RealUnit.TICKS.plural, ChatFormatting.AQUA));

        return lines;
    }

    // -------------------------------------------------------------------------
    // Text helpers
    // -------------------------------------------------------------------------

    private static MutableComponent text(String s, ChatFormatting color) {
        return Component.literal(s).withStyle(color);
    }

    private static MutableComponent gray(String s) { return text(s, ChatFormatting.GRAY); }

    private static MutableComponent header(String title) {
        return text("=== " + title + " ===", ChatFormatting.GOLD);
    }

    private static MutableComponent helpLine(String command, String description) {
        return text(command, ChatFormatting.YELLOW).append(gray(" - " + description));
    }

    private static MutableComponent statusLine(String label, MutableComponent value) {
        return text(label, ChatFormatting.YELLOW).append(value);
    }

    private static MutableComponent enabled(boolean on) {
        return on ? text("Enabled", ChatFormatting.GREEN) : text("Disabled", ChatFormatting.RED);
    }

    private static MutableComponent number(long value) {
        return text(String.valueOf(value), ChatFormatting.WHITE);
    }

    private static String plural(long count, String singular, String plural) {
        return count == 1 ? singular : plural;
    }

    // -------------------------------------------------------------------------
    // Config persistence
    // -------------------------------------------------------------------------

    private static Path configPath() {
        return configDir.resolve("svruptime.json");
    }

    // Reads every value first and only applies them if the whole file parsed, so
    // a bad file never leaves the settings half-changed. Returns false if the
    // file existed but couldn't be read; it is then kept as a .bad file.
    private static boolean loadConfig() {
        Path path = configPath();
        if (!Files.exists(path)) return true;
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
            boolean broadcast = obj.has("broadcastEnabled")      ? obj.get("broadcastEnabled").getAsBoolean()      : broadcastEnabled;
            boolean morningOn = obj.has("morningMessageEnabled") ? obj.get("morningMessageEnabled").getAsBoolean() : morningMessageEnabled;
            boolean eveningOn = obj.has("eveningMessageEnabled") ? obj.get("eveningMessageEnabled").getAsBoolean() : eveningMessageEnabled;
            boolean sleep     = obj.has("realTimeIncludesSleep") ? obj.get("realTimeIncludesSleep").getAsBoolean() : realTimeIncludesSleep;
            String  morning   = obj.has("morningMessage")        ? obj.get("morningMessage").getAsString()         : morningMessage;
            String  evening   = obj.has("eveningMessage")        ? obj.get("eveningMessage").getAsString()         : eveningMessage;
            broadcastEnabled      = broadcast;
            morningMessageEnabled = morningOn;
            eveningMessageEnabled = eveningOn;
            realTimeIncludesSleep = sleep;
            morningMessage        = morning;
            eveningMessage        = evening;
            return true;
        } catch (Exception e) {
            JsonFiles.keepBroken(path, e);
            return false;
        }
    }

    private static void saveConfig() {
        JsonObject obj = new JsonObject();
        obj.addProperty("broadcastEnabled",      broadcastEnabled);
        obj.addProperty("morningMessageEnabled", morningMessageEnabled);
        obj.addProperty("eveningMessageEnabled", eveningMessageEnabled);
        obj.addProperty("realTimeIncludesSleep", realTimeIncludesSleep);
        obj.addProperty("morningMessage",        morningMessage);
        obj.addProperty("eveningMessage",        eveningMessage);
        try {
            JsonFiles.write(configPath(), GSON.toJson(obj));
        } catch (IOException e) {
            LOGGER.warn("[svrUptime] Could not save {}: {}", configPath().getFileName(), e.toString());
        }
    }
}
