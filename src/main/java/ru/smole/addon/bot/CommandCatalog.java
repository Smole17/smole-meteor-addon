package ru.smole.addon.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The slash commands this client offers, in the exact shape Discord's bulk-overwrite
 * endpoint expects.
 *
 * <p>Kept as data rather than scattered across the executor so the constraints Discord
 * enforces — the name pattern, description length, required options first — can be
 * asserted in a unit test instead of discovered as an HTTP 400 on someone's first run.
 */
public final class CommandCatalog {

    public static final String STATUS = "status";
    public static final String MINER = "miner";
    public static final String PAUSE = "pause";
    public static final String SAY = "say";
    public static final String DISCONNECT = "disconnect";
    public static final String RECONNECT = "reconnect";
    public static final String CONNECT = "connect";
    public static final String SHOT = "shot";
    public static final String MODULES = "modules";
    public static final String TOGGLE = "toggle";

    /** Discord ApplicationCommandType.CHAT_INPUT. */
    private static final int CHAT_INPUT = 1;

    /** Discord ApplicationCommandOptionType values. */
    private static final int STRING = 3;
    private static final int INTEGER = 4;
    private static final int BOOLEAN = 5;

    private CommandCatalog() {}

    /** The whole catalogue, ready to PUT. */
    public static String json() {
        JsonArray commands = new JsonArray();

        commands.add(command(STATUS, "Post the current status and a screenshot"));

        JsonObject miner = command(MINER, "Start or stop SuperMiner");
        JsonArray minerOptions = new JsonArray();
        JsonObject state = option(STRING, "state", "What to do with the miner", true);
        JsonArray choices = new JsonArray();
        choices.add(choice("Start", "start"));
        choices.add(choice("Stop", "stop"));
        choices.add(choice("Toggle", "toggle"));
        state.add("choices", choices);
        minerOptions.add(state);
        miner.add("options", minerOptions);
        commands.add(miner);

        JsonObject pause = command(PAUSE, "Stop SuperMiner and start it again after a while");
        JsonArray pauseOptions = new JsonArray();
        JsonObject minutes = option(INTEGER, "minutes", "How long to stay stopped", true);
        minutes.addProperty("min_value", 1);
        minutes.addProperty("max_value", 240);
        pauseOptions.add(minutes);
        pause.add("options", pauseOptions);
        commands.add(pause);

        commands.add(withOptions(command(SAY, "Send a chat message or a server command as the player"),
            option(STRING, "text", "What to send; a leading slash makes it a command", true)));

        commands.add(withOptions(command(DISCONNECT, "Leave the server"),
            option(STRING, "reason", "Shown on the disconnect screen", false)));

        commands.add(command(RECONNECT, "Rejoin the last server"));

        commands.add(withOptions(command(CONNECT, "Connect to a server by address"),
            option(STRING, "address", "Server IP or hostname, e.g. play.example.com:25565", true)));

        commands.add(withOptions(command(SHOT, "Take a screenshot now"),
            option(BOOLEAN, "inventory", "Also capture the inventory screen", false)));

        commands.add(withOptions(command(MODULES, "List Meteor modules and which are active"),
            option(STRING, "filter", "Only names containing this text", false)));

        commands.add(withOptions(command(TOGGLE, "Toggle any Meteor module by name"),
            option(STRING, "module", "The module's name, e.g. super-miner", true)));

        return commands.toString();
    }

    private static JsonObject command(String name, String description) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("description", description);
        o.addProperty("type", CHAT_INPUT);
        return o;
    }

    private static JsonObject withOptions(JsonObject command, JsonObject... options) {
        JsonArray array = new JsonArray();
        for (JsonObject option : options) array.add(option);
        command.add("options", array);
        return command;
    }

    private static JsonObject option(int type, String name, String description, boolean required) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("name", name);
        o.addProperty("description", description);
        o.addProperty("required", required);
        return o;
    }

    private static JsonObject choice(String name, String value) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("value", value);
        return o;
    }
}
