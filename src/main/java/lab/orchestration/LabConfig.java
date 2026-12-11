package lab.orchestration;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@ConfigMapping(prefix = "orchestration")
interface LabConfig {
    Path workspaceRoot();
    @WithDefault("repository-cache") Path repositoryCacheRoot();
    Duration permissionTimeout();
    @WithDefault("60m") Duration acpPromptTimeout();
    boolean llmEnabled();
    Optional<String> planningAgent();
    Map<String, Agent> agents();

    interface Agent {
        String command();
        String description();
        Optional<List<String>> arguments();
        Optional<List<String>> passEnv();
        @WithDefault("1") int parallelism();
    }
}
