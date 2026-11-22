package com.ming.bidders.config;

import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.filter.AbstractRequestLoggingFilter;

import com.ming.bidders.engine.Sleeper;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The two seams the bid path needs from the outside world (randomness, real time), catalog scheduling, the
 * raw-request debug log, and (local profile) the OTLP log push.
 */
@Configuration
@EnableScheduling
public class BiddersConfig {

    private static final Logger BID_REQUESTS = LoggerFactory.getLogger("BID_REQUESTS");
    private static final int MAX_LOGGED_PAYLOAD_BYTES = 16 * 1024;

    /**
     * One randomness bean for the bid path (latency jitter, bid-rate roll, creative pick), so tests can replace it.
     * Each call delegates to the calling thread's ThreadLocalRandom — never hold a ThreadLocalRandom in a singleton.
     */
    @Bean
    RandomGenerator random() {
        return () -> ThreadLocalRandom.current().nextLong();
    }

    /**
     * The raw bid request body, logged after the request to the BID_REQUESTS logger at DEBUG (off by default; turn
     * on with BID_REQUESTS_LOG_LEVEL=DEBUG). Only on /bid/*. The engine only sees the parsed request, so the raw
     * body has to come from a servlet filter. The payload is cut at {@value #MAX_LOGGED_PAYLOAD_BYTES} bytes.
     */
    @Bean
    FilterRegistrationBean<AbstractRequestLoggingFilter> bidRequestLogging() {
        var filter = new AbstractRequestLoggingFilter() {
            @Override
            protected boolean shouldLog(HttpServletRequest request) {
                return BID_REQUESTS.isDebugEnabled();
            }

            @Override
            protected void beforeRequest(HttpServletRequest request, String message) {
                // only the after-request line carries the payload
            }

            @Override
            protected void afterRequest(HttpServletRequest request, String message) {
                BID_REQUESTS.debug(message);
            }
        };
        filter.setIncludePayload(true);
        filter.setMaxPayloadLength(MAX_LOGGED_PAYLOAD_BYTES);
        filter.setAfterMessagePrefix("");
        filter.setAfterMessageSuffix("");
        var registration = new FilterRegistrationBean<AbstractRequestLoggingFilter>(filter);
        registration.addUrlPatterns("/bid/*");
        return registration;
    }

    /**
     * Hands Boot's OpenTelemetry SDK to the Logback OTel appender, so log records go over OTLP to the local SigNoz.
     * Boot does not install the appender itself. Lines logged before this runs are buffered by the appender and sent
     * once installed. Deliberately unconditional: install() only wires OTEL appenders that already exist, and
     * logback-spring.xml declares one under the local profile only. That XML is the single switch; on EKS this is a
     * no-op and the SigNoz agent tails stdout instead.
     */
    @Bean
    InitializingBean otlpLogAppenderInstaller(OpenTelemetry openTelemetry) {
        return () -> OpenTelemetryAppender.install(openTelemetry);
    }

    /** Real latency: Thread.sleep on the request's virtual thread. An interrupt ends the sleep early. */
    @Bean
    Sleeper sleeper() {
        return milliseconds -> {
            try {
                Thread.sleep(milliseconds);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        };
    }
}
