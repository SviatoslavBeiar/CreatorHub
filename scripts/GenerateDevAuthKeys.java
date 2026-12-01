import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;

public class GenerateDevAuthKeys {

    public static void main(String[] args) throws Exception {
        if (args.length > 1) {
            throw new IllegalArgumentException("Usage: java scripts/GenerateDevAuthKeys.java [directory]");
        }
        Path directory = Path.of(args.length == 0 ? ".local/auth-keys" : args[0]).toAbsolutePath().normalize();
        Path privateKey = directory.resolve("private.pem");
        Path publicKey = directory.resolve("public.pem");
        if (Files.isRegularFile(privateKey, LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(publicKey, LinkOption.NOFOLLOW_LINKS)) {
            System.out.println("Existing development signing keys were retained.");
            return;
        }
        if (Files.exists(privateKey, LinkOption.NOFOLLOW_LINKS) || Files.exists(publicKey, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Development key files are incomplete. Keep them intact and choose another directory.");
        }

        boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        if (posix) {
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectories(directory);
        }

        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(3072);
        var pair = generator.generateKeyPair();
        createPrivateKey(privateKey, posix);
        Files.writeString(privateKey, pem("PRIVATE KEY", pair.getPrivate().getEncoded()), StandardOpenOption.WRITE);
        Files.writeString(publicKey, pem("PUBLIC KEY", pair.getPublic().getEncoded()), StandardOpenOption.CREATE_NEW);
        System.out.println("Created a development signing key pair with a restricted private key.");
    }

    private static void createPrivateKey(Path path, boolean posix) throws IOException {
        if (posix) {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            return;
        }

        Files.createFile(path);
        AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (acl == null) {
            throw new IOException("This filesystem cannot protect the development private key.");
        }
        acl.setAcl(List.of(AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .build()));
    }

    private static String pem(String label, byte[] encoded) {
        var encoder = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII));
        return "-----BEGIN " + label + "-----\n" + encoder.encodeToString(encoded)
                + "\n-----END " + label + "-----\n";
    }
}
