/*
 * Copyright (C) 2025 Viktor Alexander Hartung
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.hartrusion.rbmksim;

import com.hartrusion.alarm.AlarmListSnapshot;
import com.hartrusion.alarm.AlarmManager;
import com.hartrusion.values.ValueHandler;
import com.hartrusion.mvc.ActionCommand;
import com.hartrusion.mvc.Controller;
import com.hartrusion.mvc.ModelListener;
import com.hartrusion.mvc.ModelManipulation;
import com.hartrusion.mvc.net.ClassBlueprints;
import com.hartrusion.mvc.net.SocketServer;
import com.hartrusion.rbmksim.gui.ExceptionPopup;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Main cyclic loop that gets called each 100 ms. Holds references to the
 * simulation subsystems and manages loading and saving the state.
 *
 * @author Viktor Alexander Hartung
 */
public class MainLoop implements Runnable, ModelManipulation {

    private static final Logger LOGGER = Logger.getLogger(
            MainLoop.class.getName());

    private ModelListener controller;
    private ModelListener safeController;

    private final ReactorCore core = new ReactorCore();
    private final ThermalLayout process = new ThermalLayout();
    private final Turbine turbine = new Turbine();

    /**
     * Replacement model that runs instead of the reactor core and the thermal
     * layout after the reactor has exploded. It is null as long as the reactor
     * is intact, and it is created new on each explosion and dropped again
     * when a save game is loaded.
     */
    private PostExplosionModel postExplosionModel;

    private ValueHandler outputValues = new ValueHandler();
    public AlarmManager alarms = new AlarmManager(); // temporary public

    private boolean pause;

    long maxTime;
    long initialIterations = 0;

    private final Object simLock = new Object();

    public void init() {
        safeController = (ModelListener) java.lang.reflect.Proxy.newProxyInstance(
                ModelListener.class.getClassLoader(),
                new Class<?>[]{ModelListener.class},
                (proxy, method, args) -> {
                    if ("propertyChange".equals(method.getName())
                            && args != null && args.length == 1
                            && args[0] instanceof java.beans.PropertyChangeEvent evt
                            && (evt.getPropertyName() == null
                            || evt.getNewValue() == null)) {
                        return null;
                    }
                    return method.invoke(controller, args);
                });
        core.registerAlarmManager(alarms);
        core.init();
        core.registerParameterOutput(outputValues);
        core.registerController(safeController);

        process.registerReactor(core);
        process.registerTurbine(turbine);

        process.registerParameterOutput(outputValues);
        process.registerController(safeController);
        process.registerAlarmManager(alarms);
        process.init();

        turbine.registerThermalLayout(process);
        turbine.registerAlarmManager(alarms);
        turbine.init();
        turbine.registerParameterOutput(outputValues);
        turbine.registerController(safeController);
    }

    @SuppressWarnings("unchecked")
    @Override
    public void run() {
        synchronized (simLock) {
            long startTime, stopTime;
            startTime = System.nanoTime();

            try {
                // Get all the values and GUI commands first.
                controller.fireActions();
                if (!pause) {
                    if (postExplosionModel != null) {
                        // The turbine runs first because the post explosion model
                        // overwrites the frozen turbine temperatures that the
                        // turbine still writes.
                        turbine.run();
                        postExplosionModel.run();
                    } else {
                        core.run();
                        if (core.isExploded()) {
                            startPostExplosionModel();
                        } else {
                            process.run();
                            // process.run has updated the whole dynamic model by 1
                            // cycle, the data of all the fuel cells is organized in
                            // the core so we call it from there:
                            core.runProcessResults();
                            turbine.run();
                        }
                    }
                    // Send all measurement data to the GUI by generating a snapshot
                    // and sending them to the GUI, this will generate a history of
                    // values there (implemented for network view)
                    controller.propertyChange("OutputSnapshot",
                            outputValues.getSnapshot());

                    controller.propertyChange("AlarmListSnapshot",
                            AlarmListSnapshot.fromAlarmList(alarms.getAlarmList()));
                }
            } catch (Exception e) {
                pause = true;
                ExceptionPopup.show(e);
                // System.exit(0);
            }

            stopTime = System.nanoTime();
            if (stopTime - startTime > maxTime) {
                if (initialIterations > 2) {
                    maxTime = stopTime - startTime;
                    LOGGER.log(Level.INFO, "New max cyclic time: "
                            + maxTime / 1000 + " us");
                } else {
                    initialIterations++;
                }
            }
        }
    }

    /**
     * Replaces the reactor core and the thermal layout by the post explosion
     * model, which is initialized with the state of the thermal layout at
     * this moment. From now on, neither the core nor the thermal layout are
     * calculated or receive user actions.
     * <p>
     * LLM code generated with Claude Opus 5.5.
     */
    private void startPostExplosionModel() {
        SaveGame explosionState = new SaveGame();
        process.saveTo(explosionState);
        postExplosionModel = new PostExplosionModel();
        postExplosionModel.registerController(safeController);
        postExplosionModel.registerParameterOutput(outputValues);
        postExplosionModel.registerAlarmManager(alarms);
        postExplosionModel.registerTurbine(turbine);
        postExplosionModel.init(explosionState);
        LOGGER.log(Level.INFO, "Reactor exploded, switched to the post "
                + "explosion model.");
    }

    @Override
    public void updateNotification(String propertyName) {

    }

    @Override // Called from controller upon fireActions here in run()
    public void handleAction(ActionCommand ac) {
        LOGGER.log(Level.INFO, "Received Action: " + ac.getPropertyName()
                + ", Value: " + ac.getValue());

        if (ac.getPropertyName().equals("PauseSimulation")) {
            pause = !pause;
        }

        if (ac.getPropertyName().equals("AcknowledgeAlarms")) {
            alarms.acknowledge();
        }

        if (ac.getPropertyName().equals("SaveSimulationState")) {
            synchronized (simLock) {
                if (postExplosionModel != null) {
                    // The explosion ends the game, its state cannot be saved.
                    LOGGER.log(Level.WARNING, "Saving is not possible after the "
                            + "explosion, the simulation state was not saved.");
                    return;
                }
                try (ObjectOutputStream oos = new ObjectOutputStream(
                        new FileOutputStream(
                                new File((String) ac.getValue())))) {
                    SaveGame save = new SaveGame();
                    process.saveTo(save);
                    core.saveTo(save);
                    turbine.saveTo(save);
                    oos.writeObject(save);
                    LOGGER.log(Level.INFO, "Simulation state saved to: "
                            + ac.getValue());
                } catch (IOException e) {
                    ExceptionPopup.show(e);
                }
            }
            return;
        }

        if (ac.getPropertyName().equals("LoadSimulationState")) {
            synchronized (simLock) {
                initialIterations = 0; // first iteration will be very long.
                try (ObjectInputStream ois = new ObjectInputStream(
                        new FileInputStream(
                                new File((String) ac.getValue())))) {
                    SaveGame save = (SaveGame) ois.readObject();
                    if (postExplosionModel != null) {
                        // The pumps and valves send their states only on change,
                        // so restore their pre-explosion display states first.
                        postExplosionModel.restoreFrozenDisplayStates();
                        postExplosionModel = null;
                        controller.propertyChange("PostExplosionModelEnded", null);
                    }
                    alarms.clear();
                    core.load(save);
                    process.load(save);
                    turbine.load(save);
                    LOGGER.log(Level.INFO, "Simulation state loaded from: "
                            + ac.getValue() + " (saved at: "
                            + save.getTimestamp() + ")");
                } catch (IOException | ClassNotFoundException e) {
                    ExceptionPopup.show(e);
                }
            }
            return;
        }

        if (ac.getPropertyName().equals("StartServer")) {
            // Build Server
            ClassBlueprints registry = CommBlueprints.createCommBlueprints();

            SocketServer netServer = new SocketServer((Controller) controller, registry);
            new Thread(() -> {
                try {
                    netServer.startServer(26486);
                } catch (IOException e) {
                    e.printStackTrace();
                }
            }).start();
            new Thread(new UdpPlayerRelay(26486), "RbmkUdpRelay").start();
            return;
        }

        if (pause) {
            return; // irgnore commands during pause
        }
        if (postExplosionModel != null) {
            turbine.handleAction(ac);
            postExplosionModel.handleAction(ac);
            return;
        }
        core.handleAction(ac);
        process.handleAction(ac);
        turbine.handleAction(ac);
    }

    @Override // called on initialization
    public void registerController(ModelListener controller) {
        this.controller = controller;
        core.registerController(controller);
    }
}
