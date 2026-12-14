package id.digidaw.opening;

import java.util.UUID;

/** Satu member yang diperkenalkan di opening. texture/signature boleh null. */
public record Member(UUID uuid, String name, int number, String quote, String texture, String signature) {
}
