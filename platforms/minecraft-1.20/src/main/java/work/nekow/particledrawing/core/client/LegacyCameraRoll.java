package work.nekow.particledrawing.core.client;

/** 1.20 的 GameRenderer 从 pitch、yaw 构造视图，需另行叠加当前相机的滚转。 */
public interface LegacyCameraRoll {
    float pd$getRollRadians();
}
