package io.github.mabartos.context.ip.allowlist;

import io.github.mabartos.context.ip.IPAddress;
import io.github.mabartos.context.ip.IpAddressUtils;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Parses allowlist entry strings and performs IPv4 membership checks.
 * <p>
 * Hyphen ranges follow the same {@link IPAddress#parse(String)} /
 * {@link IPAddress#isInRange(IPAddress, IPAddress)} pattern as core
 * {@code IpAddressUtils} range matching. CIDR is parsed locally then stored as an interval.
 */
public final class IpAllowlistMatcher {

    private static final Logger logger = Logger.getLogger(IpAllowlistMatcher.class);

    private final IpAllowlistIndex index;

    private IpAllowlistMatcher(IpAllowlistIndex index) {
        this.index = index;
    }

    public static IpAllowlistMatcher fromEntries(List<String> entries) {
        List<IpAllowlistEntry> parsed = new ArrayList<>();
        for (String entry : entries) {
            parseEntry(entry).ifPresent(parsed::add);
        }
        return new IpAllowlistMatcher(IpAllowlistIndex.of(parsed));
    }

    public boolean isEmpty() {
        return index.isEmpty();
    }

    public boolean contains(IPAddress ip) {
        IPAddress normalized = normalizeClientIp(ip);
        if (normalized == null) {
            return false;
        }
        return index.contains(normalized);
    }

    public static boolean isValidEntry(String entry) {
        if (entry == null || entry.isBlank()) {
            return false;
        }
        return parseEntry(entry).isPresent();
    }

    static Optional<IpAllowlistEntry> parseEntry(String entry) {
        if (entry == null) {
            return Optional.empty();
        }
        var trimmed = entry.trim();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }

        if (trimmed.contains("/")) {
            IpAllowlistEntry cidr = CidrRange.parseIpv4(trimmed);
            if (cidr == null) {
                logger.warnf("Ignoring invalid IPv4 CIDR allowlist entry: %s", entry);
                return Optional.empty();
            }
            return Optional.of(cidr);
        }

        // Same hyphen-range shape as IpAddressUtils.manageRange: "start-end"
        if (trimmed.contains("-")) {
            var parts = trimmed.split("-", 2);
            if (parts.length != 2) {
                logger.warnf("Ignoring invalid IPv4 range allowlist entry: %s", entry);
                return Optional.empty();
            }
            IPAddress start = parseIpv4Literal(parts[0].trim());
            IPAddress end = parseIpv4Literal(parts[1].trim());
            if (!isIpv4(start) || !isIpv4(end) || start.compareTo(end) > 0) {
                logger.warnf("Ignoring invalid IPv4 range allowlist entry: %s", entry);
                return Optional.empty();
            }
            return Optional.of(IpAllowlistEntry.of(start, end));
        }

        IPAddress single = parseIpv4Literal(trimmed);
        if (!isIpv4(single)) {
            logger.warnf("Ignoring invalid IPv4 allowlist entry: %s", entry);
            return Optional.empty();
        }
        return Optional.of(IpAllowlistEntry.single(single));
    }

    /**
     * Strict dotted quad: {@link IPAddress#parse(String)} alone resolves host names and reads "192.168.1" as 192.168.0.1.
     */
    static IPAddress parseIpv4Literal(String value) {
        return IpAddressUtils.IP_PATTERN.matcher(value).matches() ? IPAddress.parse(value) : null;
    }

    static IPAddress normalizeClientIp(IPAddress ip) {
        if (ip == null || ip.isIPv4()) {
            return ip;
        }
        // the string form of an IPv4-mapped address is already dotted
        return ip.isIPv4Convertible() ? IPAddress.parse(ip.toString()) : null;
    }

    private static boolean isIpv4(IPAddress ip) {
        return ip != null && ip.isIPv4();
    }
}
