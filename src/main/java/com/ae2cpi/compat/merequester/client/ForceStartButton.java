package com.ae2cpi.compat.merequester.client;

import net.minecraft.network.chat.Component;

import java.util.List;

public interface ForceStartButton {
    void ae2cpi$configure(List<Component> tooltipOn, List<Component> tooltipOff);

    void ae2cpi$setState(boolean forceStart);
}
