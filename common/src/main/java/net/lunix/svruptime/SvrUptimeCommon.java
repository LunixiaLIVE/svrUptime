package net.lunix.svruptime;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.Permissions;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class SvrUptimeCommon {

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
    // 12-month remainder -- "1 Year, 12 Months" instead of rolling up.
    private static final long SECONDS_PER_MONTH   = SECONDS_PER_YEAR / 12L;
    private static final long SECONDS_PER_DECADE  = SECONDS_PER_YEAR * 10L;

    // -------------------------------------------------------------------------
    // Unit ladders
    //
    // Both are ordered smallest -> largest; ordinal position drives the cascade,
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

    private static boolean broadcastEnabled      = true;
    private static boolean morningMessageEnabled = true;
    private static boolean eveningMessageEnabled = true;
    private static String  morningMessage        = "§6☀ A new day has begun.";
    private static String  eveningMessage        = "§9☾ The night has come.";

    // Whether the Real Time view counts the time sleeping fast-forwarded through.
    //
    // Sleeping fast-forwards the world clock to dawn: roughly ten minutes of
    // world time passes in about five seconds of real time, and the ticks in
    // between never execute. Nothing about the server pauses -- it keeps ticking
    // at 20 TPS throughout -- so that stretch is world time the server never spent.
    //
    // On  — Real Time counts the fast-forwarded stretch, converting from the same
    //       day/night clock as Minecraft Time, so the two views always agree. It
    //       answers "how much world time has this world been through".
    // Off — Real Time counts only executed ticks, answering "how many real seconds
    //       has this server actually spent". It stops lining up with the Minecraft
    //       Time above it, by design.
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

    // -------------------------------------------------------------------------
    // Commands — the platform entrypoint registers its native command event and
    // forwards the dispatcher here.
    // -------------------------------------------------------------------------

    public static void registerCommands(
            com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher) {

        // /uptime query — both views, nothing capped.
        var query = Commands.literal("query")
            .executes(ctx -> queryBoth(ctx.getSource(), McUnit.MILLENNIA, RealUnit.DECADES));

        // /uptime query <unit> — legacy form, kept from 1.2.6. Caps both views.
        for (McUnit unit : McUnit.values()) {
            query.then(Commands.literal(unit.id)
                .executes(ctx -> queryBoth(ctx.getSource(), unit, RealUnit.clampFrom(unit))));
        }

        // /uptime query gametime [unit] — Minecraft Time only.
        var gametime = Commands.literal("gametime")
            .executes(ctx -> queryMinecraft(ctx.getSource(), McUnit.MILLENNIA));
        for (McUnit unit : McUnit.values()) {
            gametime.then(Commands.literal(unit.id)
                .executes(ctx -> queryMinecraft(ctx.getSource(), unit)));
        }

        // /uptime query realtime [unit] — Real Time only.
        var realtime = Commands.literal("realtime")
            .executes(ctx -> queryReal(ctx.getSource(), RealUnit.DECADES));
        for (RealUnit unit : RealUnit.values()) {
            realtime.then(Commands.literal(unit.id)
                .executes(ctx -> queryReal(ctx.getSource(), unit)));
        }

        query.then(gametime).then(realtime);

        var admin = Commands.literal("admin")
            .requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
            .then(Commands.literal("broadcast")
                .then(Commands.literal("enable") .executes(ctx -> setBroadcast(ctx.getSource(), true)))
                .then(Commands.literal("disable").executes(ctx -> setBroadcast(ctx.getSource(), false))))
            .then(Commands.literal("morning")
                .then(Commands.literal("enable") .executes(ctx -> setMorning(ctx.getSource(), true)))
                .then(Commands.literal("disable").executes(ctx -> setMorning(ctx.getSource(), false))))
            .then(Commands.literal("evening")
                .then(Commands.literal("enable") .executes(ctx -> setEvening(ctx.getSource(), true)))
                .then(Commands.literal("disable").executes(ctx -> setEvening(ctx.getSource(), false))))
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
        source.sendSystemMessage(Component.literal("§6=== Server Uptime ==="));
        buildMcLines(currentTicks(source.getServer()), largestUnit)
            .forEach(source::sendSystemMessage);
        return 1;
    }

    private static int queryReal(CommandSourceStack source, RealUnit largestUnit) {
        source.sendSystemMessage(Component.literal("§6=== Server Uptime ==="));
        buildRealTimeLines(realTicks(source.getServer()), largestUnit)
            .forEach(source::sendSystemMessage);
        return 1;
    }

    private static int showHelp(CommandSourceStack source) {
        source.sendSystemMessage(Component.literal("§6=== SvrUptime Help ==="));
        source.sendSystemMessage(Component.literal("§e/uptime query [unit] §7— Show both clocks (optional: largest unit to display)"));
        source.sendSystemMessage(Component.literal("§e/uptime query gametime [unit] §7— Minecraft Time only"));
        source.sendSystemMessage(Component.literal("§e/uptime query realtime [unit] §7— Real Time only"));
        source.sendSystemMessage(Component.literal("§7  Minecraft units: ticks, days, months, years, decades, centuries, millennia"));
        source.sendSystemMessage(Component.literal("§7  Real units: ticks, seconds, minutes, hours, days, months, years, decades"));
        source.sendSystemMessage(Component.literal("§e/uptime help §7— Show this help message"));
        if (source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            source.sendSystemMessage(Component.literal("§c--- Admin ---"));
            source.sendSystemMessage(Component.literal("§e/uptime admin broadcast enable|disable §7— Toggle the daily uptime broadcast"));
            source.sendSystemMessage(Component.literal("§e/uptime admin morning enable|disable §7— Toggle the morning message"));
            source.sendSystemMessage(Component.literal("§e/uptime admin evening enable|disable §7— Toggle the evening message"));
            source.sendSystemMessage(Component.literal("§e/uptime admin sleeptime enable|disable §7— Count time that sleeping fast-forwarded through"));
            source.sendSystemMessage(Component.literal("§7  Enabled: world time. Disabled: actual server runtime."));
            source.sendSystemMessage(Component.literal("§e/uptime admin status §7— Show current settings"));
        }
        return 1;
    }

    private static int adminStatus(CommandSourceStack source) {
        MinecraftServer server = source.getServer();
        long clockTicks = currentTicks(server);
        long gameTicks  = currentGameTicks(server);
        long realDays   = realTicks(server) / TICKS_PER_SECOND / SECONDS_PER_DAY;

        source.sendSystemMessage(Component.literal("§6=== SvrUptime Status ==="));
        source.sendSystemMessage(Component.literal("§eBroadcast: "        + (broadcastEnabled      ? "§aEnabled" : "§cDisabled")));
        source.sendSystemMessage(Component.literal("§eMorning Message: "  + (morningMessageEnabled  ? "§aEnabled" : "§cDisabled")));
        source.sendSystemMessage(Component.literal("§eEvening Message: "  + (eveningMessageEnabled  ? "§aEnabled" : "§cDisabled")));
        source.sendSystemMessage(Component.literal("§eCount Sleep Time: " + (realTimeIncludesSleep ? "§aEnabled" : "§cDisabled")));
        source.sendSystemMessage(Component.literal("§eWorld Clock Ticks: §f"    + clockTicks));
        source.sendSystemMessage(Component.literal("§eExecuted Ticks: §f"       + gameTicks));
        source.sendSystemMessage(Component.literal("§eFast-Forwarded Ticks: §f" + (clockTicks - gameTicks)));
        source.sendSystemMessage(Component.literal("§eReal Days Elapsed: §f"     + realDays));
        return 1;
    }

    private static int setBroadcast(CommandSourceStack source, boolean enabling) {
        broadcastEnabled = enabling;
        saveConfig();
        source.sendSystemMessage(Component.literal(enabling ? "§aBroadcast enabled." : "§cBroadcast disabled."));
        return 1;
    }

    private static int setMorning(CommandSourceStack source, boolean enabling) {
        morningMessageEnabled = enabling;
        saveConfig();
        source.sendSystemMessage(Component.literal(enabling ? "§aMorning message enabled." : "§cMorning message disabled."));
        return 1;
    }

    private static int setEvening(CommandSourceStack source, boolean enabling) {
        eveningMessageEnabled = enabling;
        saveConfig();
        source.sendSystemMessage(Component.literal(enabling ? "§aEvening message enabled." : "§cEvening message disabled."));
        return 1;
    }

    private static int setSleepTime(CommandSourceStack source, boolean enabling) {
        realTimeIncludesSleep = enabling;
        saveConfig();
        source.sendSystemMessage(Component.literal(enabling
            ? "§aReal Time now counts the time sleeping fast-forwarded through — world time."
            : "§cReal Time now counts only executed time — actual server runtime."));
        return 1;
    }

    private static int reloadConfig(CommandSourceStack source) {
        loadConfig();
        source.sendSystemMessage(Component.literal("§aSvrUptime config reloaded."));
        return 1;
    }

    // -------------------------------------------------------------------------
    // Tick / day & evening detection — called each server tick by the platform
    // -------------------------------------------------------------------------

    public static void onServerTick(MinecraftServer server) {
        if (server.overworld() == null) return;

        long dayTime    = currentTicks(server);
        long currentDay = dayTime / TICKS_PER_DAY;
        long timeOfDay  = dayTime % TICKS_PER_DAY;

        // Initialize on first tick — don't fire messages for already-passed events.
        if (lastBroadcastDay < 0) {
            lastBroadcastDay = currentDay;
            lastEveningDay   = (timeOfDay >= EVENING_TICK) ? currentDay : currentDay - 1;
            return;
        }

        // New day — uptime broadcast + morning message.
        if (currentDay > lastBroadcastDay) {
            lastBroadcastDay = currentDay;
            broadcastUptime(server);
        }

        // Evening — fires once per day when time crosses 12000.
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
    // /time set day|noon|night|midnight only ever move it forward -- a raw
    // /time set <number> is the one thing that can rewind it.
    private static long currentTicks(MinecraftServer server) {
        var world = server.overworld();
        return world == null ? 0L : world.getOverworldClockTime();
    }

    // Ticks the server has actually executed, persisted in level.dat. Sleeping
    // executes no extra ticks -- it fast-forwards the clock above -- so this never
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
    // Rendering — all figures are converted on the fly from the live tick count.
    // The whole job is a handful of divisions, so there is nothing worth holding
    // between calls, and every reading is current to the tick.
    // -------------------------------------------------------------------------

    private static List<Component> buildUptimeLines(long mcTicks, long realTicks,
                                                    McUnit mcLargest, RealUnit realLargest) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal("§6=== Server Uptime ==="));
        lines.addAll(buildMcLines(mcTicks, mcLargest));
        lines.addAll(buildRealTimeLines(realTicks, realLargest));
        return lines;
    }

    private static List<Component> buildMcLines(long totalTicks, McUnit largestUnit) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal("§a- Minecraft Time"));

        McUnit[] ladder = McUnit.values();
        long remaining  = totalTicks;

        for (int i = largestUnit.ordinal(); i >= 0; i--) {
            McUnit unit = ladder[i];
            long count  = remaining / unit.ticks;
            remaining  %= unit.ticks;

            // 1-indexed calendar: the first day of the world is Day 1. Only
            // applies when days are part of the requested range at all.
            if (unit == McUnit.DAYS) count += 1L;

            if (count > 0 || unit == McUnit.DAYS)
                lines.add(Component.literal("§e  " + count + " " + plural(count, unit.singular, unit.plural)));
        }

        return lines;
    }

    private static List<Component> buildRealTimeLines(long totalTicks, RealUnit largestUnit) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal("§d- Real Time"));

        RealUnit[] ladder = RealUnit.values();
        long remaining    = totalTicks;

        for (int i = largestUnit.ordinal(); i >= 0; i--) {
            RealUnit unit = ladder[i];
            long count    = remaining / unit.ticks;
            remaining    %= unit.ticks;

            if (count > 0)
                lines.add(Component.literal("§b  " + count + " " + plural(count, unit.singular, unit.plural)));
        }

        // Nothing reached a whole unit — say so in the smallest one there is.
        if (lines.size() == 1)
            lines.add(Component.literal("§b  0 " + RealUnit.TICKS.plural));

        return lines;
    }

    // -------------------------------------------------------------------------
    // Config persistence
    // -------------------------------------------------------------------------

    private static Path configPath() {
        return configDir.resolve("svruptime.json");
    }

    private static void loadConfig() {
        Path path = configPath();
        if (!Files.exists(path)) return;
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
            if (obj.has("broadcastEnabled"))      broadcastEnabled      = obj.get("broadcastEnabled").getAsBoolean();
            if (obj.has("morningMessageEnabled"))  morningMessageEnabled = obj.get("morningMessageEnabled").getAsBoolean();
            if (obj.has("eveningMessageEnabled"))  eveningMessageEnabled = obj.get("eveningMessageEnabled").getAsBoolean();
            if (obj.has("realTimeIncludesSleep"))  realTimeIncludesSleep = obj.get("realTimeIncludesSleep").getAsBoolean();
            if (obj.has("morningMessage"))         morningMessage        = obj.get("morningMessage").getAsString();
            if (obj.has("eveningMessage"))         eveningMessage        = obj.get("eveningMessage").getAsString();
        } catch (IOException ignored) {}
    }

    private static void saveConfig() {
        JsonObject obj = new JsonObject();
        obj.addProperty("broadcastEnabled",      broadcastEnabled);
        obj.addProperty("morningMessageEnabled",  morningMessageEnabled);
        obj.addProperty("eveningMessageEnabled",  eveningMessageEnabled);
        obj.addProperty("realTimeIncludesSleep",  realTimeIncludesSleep);
        obj.addProperty("morningMessage",         morningMessage);
        obj.addProperty("eveningMessage",         eveningMessage);
        try (Writer writer = Files.newBufferedWriter(configPath(), StandardCharsets.UTF_8)) {
            GSON.toJson(obj, writer);
        } catch (IOException ignored) {}
    }

    private static String plural(long count, String singular, String plural) {
        return count == 1 ? singular : plural;
    }
}
