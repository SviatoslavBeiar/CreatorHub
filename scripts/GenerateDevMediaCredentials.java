import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;

public class GenerateDevMediaCredentials {
    public static void main(String[] args) throws IOException {
        Path local = Path.of(".local").toAbsolutePath().normalize();
        if (args.length > 1) {
            throw new IllegalArgumentException("Usage: java scripts/GenerateDevMediaCredentials.java [.local/media.env]");
        }
        Path file = Path.of(args.length == 0 ? ".local/media.env" : args[0]).toAbsolutePath().normalize();
        if (!local.equals(file.getParent()) || Files.isSymbolicLink(local)) {
            throw new IllegalArgumentException("Choose a credentials filename directly inside the project's .local directory.");
        }
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            System.out.println("Existing development storage credentials were retained.");
            return;
        }
        Files.createDirectories(local);
        createRestrictedFile(file);
        var random = new SecureRandom();
        var hex = HexFormat.of();
        Files.writeString(file, "AWS_ACCESS_KEY_ID=" + hex.formatHex(random.generateSeed(10))
                + "\nAWS_SECRET_ACCESS_KEY=" + hex.formatHex(random.generateSeed(24)) + "\n",
                StandardOpenOption.WRITE);
        System.out.println("Created an ignored development storage credentials file.");
    }

    private static void createRestrictedFile(Path file) throws IOException {
        if (Files.getFileStore(file.getParent()).supportsFileAttributeView("posix")) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            return;
        }
        Files.createFile(file);
        var acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (acl == null) {
            throw new IOException("This filesystem cannot protect the development credentials file.");
        }
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }
}
