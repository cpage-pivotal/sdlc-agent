package org.tanzu.sdlc.host.run;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How many runs a host holds, and for how long.
 *
 * @param maxRuns the runs this host holds at once; a new one past that is refused
 * @param idleTtl how long a run with no task running is kept before it is released, its
 * agent sessions included: longer than an approval usually takes
 */
@ConfigurationProperties("sdlc.runs")
public record RunProperties(@DefaultValue("4") int maxRuns, @DefaultValue("12h") Duration idleTtl) {

}
