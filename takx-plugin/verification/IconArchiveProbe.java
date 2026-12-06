import java.lang.reflect.Proxy;
import java.nio.file.Path;
import gov.tak.api.icons.IIconSetManager;
import gov.takx.api.milsym.IMilStd2525ServiceProvider;
import gov.tak.core.icons.IconSetManager;

class IconArchiveProbe {
    public static void main(String[] args) throws Exception {
        var constructor = IconSetManager.class.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        var service = Proxy.newProxyInstance(IconArchiveProbe.class.getClassLoader(),
                new Class<?>[]{IMilStd2525ServiceProvider.class}, (proxy, method, values) -> null);
        var manager = (IIconSetManager) constructor.newInstance(null, null, service, null, true);
        var load = IconSetManager.class.getDeclaredMethod("loadIconSet", Path.class);
        load.setAccessible(true);
        load.invoke(manager, Path.of(args[0]));
        var set = manager.getIconSetByUid("f392c210-fb7c-45aa-adf1-b85b9917adf4");
        if (set == null || set.getIcons().size() != Integer.parseInt(args[1])) throw new AssertionError(set);
        for (var icon : set.getIcons()) {
            var image = manager.getIconImage(icon);
            if (image == null || image.getWidth() != 64 || image.getHeight() != 64) {
                throw new AssertionError(icon);
            }
        }
        System.out.println("Host loaded " + set.getIcons().size() + " APRS images in " + set.getGroups());
    }
}
