package dev.ledgerline;

import org.springframework.boot.SpringApplication;

/** `make run`: the app with a throwaway database and the demo turned on, reachable only from this computer. */
public class RunLocally {
    public static void main(String[] args) {
        System.setProperty("server.address", "127.0.0.1");
        System.setProperty("ledgerline.demo", "true");
        System.setProperty("ledgerline.webhooks.allow-private", "true");
        SpringApplication.from(LedgerlineApplication::main).with(LocalPostgres.class).run(args);
        System.out.println("\nReady on http://localhost:8080\n");
    }
}
