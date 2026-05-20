package com.maris7.sus;

import com.maris7.sus.command.SusCommand;
import com.maris7.sus.command.SusTabCompleter;
import com.maris7.sus.grim.GrimHook;
import com.maris7.sus.gui.SusGuiListener;
import com.maris7.sus.gui.SusGuiManager;
import com.maris7.sus.totemguard.TotemGuardHook;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MarisSusPlugin extends JavaPlugin {

    private ExecutorService workerPool;
    private GrimHook grimHook;
    private TotemGuardHook totemGuardHook;
    private SusGuiManager guiManager;
    private SusGuiListener guiListener;

    @Override
    public void onEnable() {
        
        saveDefaultConfig();
        MarisPluginStartup.bootstrap(this, "cocokea/MarisSus");
saveDefaultConfig();
        initializeComponents();
        getLogger().info("MarisSus enabled.");
    }

    @Override
    public void onDisable() {
        shutdownComponents();
    }

    public synchronized void reloadMarisSus() {
        reloadConfig();
        shutdownComponents();
        initializeComponents();
    }

    private void initializeComponents() {
        createWorkerPool();

        this.grimHook = new GrimHook(this);
        this.totemGuardHook = new TotemGuardHook(this);
        this.guiManager = new SusGuiManager(this, grimHook, totemGuardHook);
        this.guiListener = new SusGuiListener(this, guiManager);

        getServer().getPluginManager().registerEvents(guiListener, this);

        PluginCommand command = getCommand("sus");
        if (command != null) {
            command.setExecutor(new SusCommand(this, guiManager));
            command.setTabCompleter(new SusTabCompleter());
        } else {
            getLogger().severe("Command /sus is missing from plugin.yml");
        }

        grimHook.start();
        totemGuardHook.start();
    }

    private void shutdownComponents() {
        if (grimHook != null) {
            grimHook.shutdown();
        }
        if (totemGuardHook != null) {
            totemGuardHook.shutdown();
        }
        if (guiListener != null) {
            HandlerList.unregisterAll(guiListener);
            guiListener = null;
        }
        if (workerPool != null) {
            workerPool.shutdownNow();
            workerPool = null;
        }
    }

    private void createWorkerPool() {
        int workers = Math.max(2, getConfig().getInt("settings.max-workers", 2));
        this.workerPool = Executors.newFixedThreadPool(workers, runnable -> {
            Thread thread = new Thread(runnable, "MarisSus-Worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    public ExecutorService getWorkerPool() {
        return workerPool;
    }

    public GrimHook getGrimHook() {
        return grimHook;
    }

    public TotemGuardHook getTotemGuardHook() {
        return totemGuardHook;
    }

    public SusGuiManager getGuiManager() {
        return guiManager;
    }
}
