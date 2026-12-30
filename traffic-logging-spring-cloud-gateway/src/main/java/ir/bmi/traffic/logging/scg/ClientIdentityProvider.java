package ir.bmi.traffic.logging.scg;

import org.springframework.web.server.ServerWebExchange;

public interface ClientIdentityProvider {

    ClientIdentity resolve(ServerWebExchange exchange);
}