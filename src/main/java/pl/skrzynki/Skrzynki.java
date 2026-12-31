package pl.skrzynki;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class Skrzynki extends JavaPlugin implements Listener {
    private NamespacedKey klucz, skrzynka;
    private File plikDropu;
    private YamlConfiguration drop;

    /** Wylosowane, ale jeszcze nieodebrane nagrody (trwa animacja). */
    private final Map<UUID, ItemStack> czekajace = new HashMap<>();

    private static final class Losowanie implements InventoryHolder {
        Inventory okno;
        @Override public Inventory getInventory() { return okno; }
    }

    private record Nagroda(ItemStack item, double waga) {}

    /** Okno edycji dropu jednej skrzynki. */
    private static final class Edytor implements InventoryHolder {
        final String typ;
        Inventory okno;
        Edytor(String typ) { this.typ = typ; }
        @Override public Inventory getInventory() { return okno; }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        klucz = new NamespacedKey(this, "klucz");
        skrzynka = new NamespacedKey(this, "skrzynka");
        plikDropu = new File(getDataFolder(), "drop.yml");
        drop = YamlConfiguration.loadConfiguration(plikDropu);
        getServer().getPluginManager().registerEvents(this, this);
    }

    private String nazwa(String typ) {
        return getConfig().getString("skrzynki." + typ + ".nazwa", typ);
    }

    private boolean istnieje(String typ) {
        return getConfig().isConfigurationSection("skrzynki." + typ);
    }

    private static void napisz(CommandSender s, String t) {
        s.sendMessage(Component.text(t, NamedTextColor.GOLD));
    }

    /** Przedmiot z wlasna tekstura z paczki "skrzynki". */
    private ItemStack przedmiot(Material baza, String model, String tytul, int ilosc) {
        ItemStack item = new ItemStack(baza, ilosc);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("skrzynki", model));
        meta.displayName(Component.text(tytul, NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack nowyKlucz(String typ, int ilosc) {
        ItemStack item = przedmiot(Material.TRIPWIRE_HOOK, "klucz_" + typ, "Klucz: " + nazwa(typ), ilosc);
        ItemMeta meta = item.getItemMeta();
        String dopisek = getConfig().getString("opis-klucza", "Klucz kupisz na www.lorimc.pl");
        meta.lore(List.of(Component.text(dopisek, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)));
        meta.getPersistentDataContainer().set(klucz, PersistentDataType.STRING, typ);
        item.setItemMeta(meta);
        return item;
    }

    private String typKlucza(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(klucz, PersistentDataType.STRING);
    }

    private ItemDisplay wyswietlacz(Block b) {
        for (var e : b.getWorld().getNearbyEntities(b.getLocation().add(0.5, 0.5, 0.5), 0.3, 0.3, 0.3)) {
            if (e instanceof ItemDisplay d && d.getPersistentDataContainer().has(skrzynka, PersistentDataType.STRING)) {
                return d;
            }
        }
        return null;
    }

    @EventHandler
    public void klik(PlayerInteractEvent e) {
        String wRece = typKlucza(e.getItem());
        if (wRece != null) e.setCancelled(true); // klucza nie da sie postawic jako haczyka

        Block b = e.getClickedBlock();
        if (b == null || e.getHand() != EquipmentSlot.HAND || b.getType() != Material.BARRIER) return;
        ItemDisplay d = wyswietlacz(b);
        if (d == null) return;
        e.setCancelled(true);
        String typ = d.getPersistentDataContainer().get(skrzynka, PersistentDataType.STRING);
        if (!istnieje(typ)) return;
        Player p = e.getPlayer();
        List<Nagroda> nagrody = nagrody(typ);
        double suma = nagrody.stream().mapToDouble(Nagroda::waga).sum();

        if (e.getAction() == Action.LEFT_CLICK_BLOCK) {
            napisz(p, "Skrzynka " + nazwa(typ) + " może dać:");
            for (var n : nagrody) {
                napisz(p, "- " + opis(n.item()) + String.format(" (%.1f%%)", n.waga() / suma * 100));
            }
            return;
        }
        if (!typ.equals(wRece)) {
            napisz(p, "Potrzebujesz klucza: " + nazwa(typ));
            return;
        }
        if (suma <= 0) {
            napisz(p, "Ta skrzynka jest pusta.");
            return; // klucz zostaje
        }
        ItemStack wygrana = losuj(nagrody, suma);
        e.getItem().setAmount(e.getItem().getAmount() - 1);
        czekajace.put(p.getUniqueId(), wygrana);
        if (p.isSneaking()) wydaj(p); // kucanie = bez animacji
        else animacja(p, typ, nagrody, suma, wygrana);
    }

    private static ItemStack losuj(List<Nagroda> nagrody, double suma) {
        double los = ThreadLocalRandom.current().nextDouble(suma);
        for (var n : nagrody) {
            los -= n.waga();
            if (los < 0) return n.item().clone();
        }
        return nagrody.get(nagrody.size() - 1).item().clone();
    }

    /** Daje czekajaca nagrode; dzieki remove() tylko raz. */
    private void wydaj(Player p) {
        ItemStack item = czekajace.remove(p.getUniqueId());
        if (item == null) return;
        String tekst = opis(item);
        p.getInventory().addItem(item).values()
                .forEach(reszta -> p.getWorld().dropItem(p.getLocation(), reszta));
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
        napisz(p, "Wylosowałeś: " + tekst);
    }

    private void animacja(Player p, String typ, List<Nagroda> nagrody, double suma, ItemStack wygrana) {
        int kroki = 32;
        List<ItemStack> tasma = new ArrayList<>();
        for (int i = 0; i < kroki + 9; i++) tasma.add(losuj(nagrody, suma));
        tasma.set(kroki + 4, wygrana.clone()); // po ostatnim kroku wypada na srodku

        Losowanie l = new Losowanie();
        l.okno = Bukkit.createInventory(l, 27, Component.text("Otwieranie: " + nazwa(typ)));
        for (int i = 0; i < 27; i++) l.okno.setItem(i, new ItemStack(Material.GRAY_STAINED_GLASS_PANE));
        l.okno.setItem(4, new ItemStack(Material.HOPPER));
        l.okno.setItem(22, new ItemStack(Material.LIME_STAINED_GLASS_PANE));
        p.openInventory(l.okno);
        if (p.getOpenInventory().getTopInventory().getHolder() != l) wydaj(p); // okno zablokowane
        else krok(p, l, tasma, 0, kroki);
    }

    private void krok(Player p, Losowanie l, List<ItemStack> tasma, int k, int kroki) {
        // gracz zamknal okno albo wyszedl: nagrode wydal juz event zamkniecia
        if (!p.isOnline() || p.getOpenInventory().getTopInventory().getHolder() != l) {
            return;
        }
        for (int i = 0; i < 9; i++) l.okno.setItem(9 + i, tasma.get(k + i));
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.5f);
        if (k < kroki) {
            getServer().getScheduler().runTaskLater(this,
                    () -> krok(p, l, tasma, k + 1, kroki), 1 + k * k / 200);
            return;
        }
        wydaj(p);
        getServer().getScheduler().runTaskLater(this, () -> {
            if (p.getOpenInventory().getTopInventory().getHolder() == l) p.closeInventory();
        }, 40);
    }

    @EventHandler
    public void klikLosowanie(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Losowanie) e.setCancelled(true);
    }

    @EventHandler
    public void przeciaganieLosowanie(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Losowanie) e.setCancelled(true);
    }

    @EventHandler
    public void zamknieteLosowanie(InventoryCloseEvent e) {
        if (e.getInventory().getHolder() instanceof Losowanie && e.getPlayer() instanceof Player p) wydaj(p);
    }

    @EventHandler
    public void wyjscie(PlayerQuitEvent e) {
        wydaj(e.getPlayer());
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) wydaj(p);
    }

    private static String opis(ItemStack item) {
        return item.getType().name() + " x" + item.getAmount();
    }

    /** Drop z drop.yml, a jesli skrzynki nie edytowano w grze, to z config.yml. */
    private List<Nagroda> nagrody(String typ) {
        List<Nagroda> lista = new ArrayList<>();
        if (drop.isList(typ + ".przedmioty")) {
            List<?> itemy = drop.getList(typ + ".przedmioty");
            List<Double> wagi = drop.getDoubleList(typ + ".szanse");
            for (int i = 0; i < itemy.size(); i++) {
                if (itemy.get(i) instanceof ItemStack item) {
                    lista.add(new Nagroda(item, i < wagi.size() ? wagi.get(i) : 10));
                }
            }
            return lista;
        }
        for (var n : getConfig().getMapList("skrzynki." + typ + ".nagrody")) {
            Material m = Material.matchMaterial(String.valueOf(n.get("item")));
            if (m != null && n.get("ilosc") instanceof Number ile && n.get("szansa") instanceof Number w) {
                lista.add(new Nagroda(new ItemStack(m, ile.intValue()), Math.max(0, w.doubleValue())));
            } else {
                getLogger().warning("Zła nagroda w config.yml: " + n);
            }
        }
        return lista;
    }

    private void zapisz(String typ, List<Nagroda> lista) {
        drop.set(typ + ".przedmioty", lista.stream().map(Nagroda::item).toList());
        drop.set(typ + ".szanse", lista.stream().map(Nagroda::waga).toList());
        try {
            drop.save(plikDropu);
        } catch (IOException ex) {
            getLogger().severe("Nie mozna zapisac drop.yml: " + ex.getMessage());
        }
    }

    // w edytorze nic nie mozna przeniesc: klik w swoim ekwipunku kopiuje, klik u gory usuwa
    @EventHandler
    public void klikEdytor(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Edytor ed)) return;
        e.setCancelled(true);
        ItemStack item = e.getCurrentItem();
        if (item == null || item.getType().isAir()) return;
        if (e.getRawSlot() < ed.okno.getSize()) ed.okno.setItem(e.getRawSlot(), null);
        else if (ed.okno.firstEmpty() >= 0) ed.okno.setItem(ed.okno.firstEmpty(), item.clone());
    }

    @EventHandler
    public void przeciaganie(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Edytor) e.setCancelled(true);
    }

    @EventHandler
    public void zamkniecie(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof Edytor ed)) return;
        List<Nagroda> stare = new ArrayList<>(nagrody(ed.typ));
        List<Nagroda> nowe = new ArrayList<>();
        for (ItemStack item : ed.okno.getContents()) {
            if (item == null || item.getType().isAir()) continue;
            double waga = 10;
            for (int i = 0; i < stare.size(); i++) {
                if (stare.get(i).item().equals(item)) {
                    waga = stare.remove(i).waga();
                    break;
                }
            }
            nowe.add(new Nagroda(item.clone(), waga));
        }
        zapisz(ed.typ, nowe);
        if (e.getPlayer() instanceof Player p) napisz(p, "Zapisano drop skrzynki " + nazwa(ed.typ) + ".");
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        if (args.length == 0) return false;
        switch (args[0].toLowerCase()) {
            case "postaw" -> {
                if (!(s instanceof Player p) || args.length != 2 || !istnieje(args[1])) return false;
                Block cel = p.getTargetBlockExact(5);
                if (cel == null) { napisz(p, "Popatrz na blok, na którym ma stać skrzynka."); return true; }
                Block b = cel.getRelative(0, 1, 0);
                if (!b.getType().isAir()) { napisz(p, "Nad tym blokiem nie ma miejsca."); return true; }
                b.setType(Material.BARRIER);
                Location l = b.getLocation().add(0.5, 0.5, 0.5);
                p.getWorld().spawn(l, ItemDisplay.class, d -> {
                    d.setItemStack(przedmiot(Material.PAPER, "skrzynka_" + args[1], nazwa(args[1]), 1));
                    d.getPersistentDataContainer().set(skrzynka, PersistentDataType.STRING, args[1]);
                });
                napisz(p, "Postawiono skrzynkę.");
            }
            case "usun" -> {
                if (!(s instanceof Player p)) return false;
                Block b = p.getTargetBlockExact(5);
                ItemDisplay d = b == null ? null : wyswietlacz(b);
                if (d == null) { napisz(p, "Nie patrzysz na skrzynkę."); return true; }
                d.remove();
                b.setType(Material.AIR);
                napisz(p, "Usunięto.");
            }
            case "edytuj" -> {
                if (!(s instanceof Player p) || args.length != 2 || !istnieje(args[1])) return false;
                Edytor ed = new Edytor(args[1]);
                ed.okno = Bukkit.createInventory(ed, 54, Component.text("Drop: " + nazwa(args[1])));
                for (var n : nagrody(args[1])) {
                    if (ed.okno.firstEmpty() >= 0) ed.okno.setItem(ed.okno.firstEmpty(), n.item().clone());
                }
                p.openInventory(ed.okno);
            }
            case "lista" -> {
                if (args.length != 2 || !istnieje(args[1])) return false;
                var lista = nagrody(args[1]);
                double suma = lista.stream().mapToDouble(Nagroda::waga).sum();
                for (int i = 0; i < lista.size(); i++) {
                    var n = lista.get(i);
                    napisz(s, (i + 1) + ". " + opis(n.item()) + " - waga " + n.waga()
                            + String.format(" (%.1f%%)", suma > 0 ? n.waga() / suma * 100 : 0));
                }
            }
            case "szansa" -> {
                if (args.length != 4 || !istnieje(args[1])) return false;
                var lista = new ArrayList<>(nagrody(args[1]));
                try {
                    int nr = Integer.parseInt(args[2]) - 1;
                    double waga = Double.parseDouble(args[3]);
                    if (nr < 0 || nr >= lista.size() || !(waga >= 0 && waga <= 1_000_000)) return false;
                    lista.set(nr, new Nagroda(lista.get(nr).item(), waga));
                } catch (NumberFormatException ex) {
                    return false;
                }
                zapisz(args[1], lista);
                napisz(s, "Zmieniono szansę.");
            }
            case "klucz" -> {
                if (args.length < 3 || !istnieje(args[2])) return false;
                Player cel = Bukkit.getPlayerExact(args[1]);
                int ile = 1;
                try {
                    if (args.length > 3) ile = Math.clamp(Integer.parseInt(args[3]), 1, 64);
                } catch (NumberFormatException ex) {
                    return false;
                }
                if (cel == null) { napisz(s, "Gracz nie jest online."); return true; }
                cel.getInventory().addItem(nowyKlucz(args[2], ile)).values()
                        .forEach(reszta -> cel.getWorld().dropItem(cel.getLocation(), reszta));
                napisz(s, "Dano klucze: " + ile + " dla " + cel.getName());
            }
            default -> { return false; }
        }
        return true;
    }
}
