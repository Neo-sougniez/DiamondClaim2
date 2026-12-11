package fr.diamondclaim;

import java.util.*;
import net.minecraft.commands.Commands;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

@Mod("diamondclaim")
public class DiamondClaim {
    public DiamondClaim() { MinecraftForge.EVENT_BUS.register(this); }
    record Claim(UUID owner, String name, Set<UUID> trusted, boolean pvp) {}
    static class Data extends SavedData {
        final Map<String, Claim> claims = new HashMap<>();
        static Data load(CompoundTag tag) {
            Data d = new Data();
            ListTag list = tag.getList("claims", Tag.TAG_COMPOUND);
            for (int i=0;i<list.size();i++) {
                CompoundTag c = list.getCompound(i);
                Set<UUID> trusted = new HashSet<>();
                ListTag t = c.getList("trusted", Tag.TAG_STRING);
                for(int j=0;j<t.size();j++) trusted.add(UUID.fromString(t.getString(j)));
                d.claims.put(c.getString("key"),new Claim(c.getUUID("owner"),c.getString("name"),trusted,c.getBoolean("pvp")));
            }
            return d;
        }
        @Override public CompoundTag save(CompoundTag tag) {
            ListTag list = new ListTag();
            claims.forEach((key,c)-> {
                CompoundTag n = new CompoundTag(); n.putString("key",key); n.putUUID("owner",c.owner()); n.putString("name",c.name());
                ListTag t = new ListTag(); c.trusted().forEach(u->t.add(StringTag.valueOf(u.toString()))); n.putBoolean("pvp",c.pvp()); n.put("trusted",t); list.add(n);
            });
            tag.put("claims",list); return tag;
        }
    }
    static Data data(ServerLevel l) { return l.getServer().overworld().getDataStorage().computeIfAbsent(Data::load,Data::new,"diamondclaim"); }
    static String key(ServerLevel l, BlockPos p) { ChunkPos c = new ChunkPos(p); return l.dimension().location()+" / "+c.x+" / "+c.z; }
    static Claim claim(ServerPlayer p) { return data(p.serverLevel()).claims.get(key(p.serverLevel(),p.blockPosition())); }
    static int msg(ServerPlayer p,String s,int result) { p.sendSystemMessage(Component.literal(s)); return result; }
    static boolean allowed(ServerPlayer p, BlockPos pos) {
        Claim c = data(p.serverLevel()).claims.get(key(p.serverLevel(),pos));
        return c==null || c.owner().equals(p.getUUID()) || c.trusted().contains(p.getUUID());
    }
    static int buy(ServerPlayer p) {
        if(claim(p)!=null) return msg(p,"Chunk deja reserve.",0);
        var inv=p.getInventory(); int count=0;
        for(var s:inv.items) if(s.is(Items.DIAMOND)) count+=s.getCount();
        if(count<10) return msg(p,"Il faut 10 diamants.",0);
        int left=10;
        for(var s:inv.items) if(s.is(Items.DIAMOND)&&left>0) { int n=Math.min(left,s.getCount()); s.shrink(n); left-=n; }
        inv.setChanged(); Data d=data(p.serverLevel());
        d.claims.put(key(p.serverLevel(),p.blockPosition()),new Claim(p.getUUID(),p.getGameProfile().getName(),new HashSet<>(),false)); d.setDirty();
        return msg(p,"Chunk achete pour 10 diamants !",1);
    }
    static int remove(ServerPlayer p) {
        Claim c=claim(p); if(c==null||!c.owner().equals(p.getUUID())) return msg(p,"Ce chunk ne vous appartient pas.",0);
        Data d=data(p.serverLevel()); d.claims.remove(key(p.serverLevel(),p.blockPosition())); d.setDirty(); return msg(p,"Chunk libere, sans remboursement.",1);
    }
    static int trust(ServerPlayer p,ServerPlayer other,boolean add) {
        Claim c=claim(p); if(c==null||!c.owner().equals(p.getUUID())) return msg(p,"Ce chunk ne vous appartient pas.",0);
        if(add)c.trusted().add(other.getUUID()); else c.trusted().remove(other.getUUID()); data(p.serverLevel()).setDirty(); return msg(p,"Autorisation mise a jour.",1);
    }
    static int pvp(ServerPlayer p, boolean enabled) {
        Claim c=claim(p); if(c==null || (!c.owner().equals(p.getUUID()) && !p.hasPermissions(2))) return msg(p,"Acces refuse.",0);
        Data d=data(p.serverLevel()); d.claims.put(key(p.serverLevel(),p.blockPosition()),new Claim(c.owner(),c.name(),c.trusted(),enabled)); d.setDirty();
        return msg(p,"PvP : "+(enabled?"ON":"OFF"),1);
    }
    static Claim at(ServerLevel l, BlockPos p) { return data(l).claims.get(key(l,p)); }
    static boolean protectedAt(ServerLevel l, BlockPos p) { return at(l,p)!=null; }
    static boolean authorized(Claim c, UUID u) { return c==null || (u!=null && (c.owner().equals(u)||c.trusted().contains(u))); }
    static UUID actor(net.minecraft.world.entity.Entity e) {
        if(e instanceof net.minecraft.world.entity.player.Player p) return p.getUUID();
        if(e instanceof net.minecraft.world.entity.projectile.Projectile p && p.getOwner()!=null && p.getOwner()!=e) return actor(p.getOwner());
        return null;
    }
    @SubscribeEvent public void damage(net.minecraftforge.event.entity.living.LivingAttackEvent e) {
        if(!(e.getEntity().level() instanceof ServerLevel l)) return;
        Claim c=at(l,e.getEntity().blockPosition()); if(c==null) return;
        UUID u=actor(e.getSource().getEntity());
        if(e.getEntity() instanceof ServerPlayer p) { if(!c.pvp() && u!=null && !u.equals(p.getUUID())) e.setCanceled(true); }
        else if(!(e.getEntity() instanceof net.minecraft.world.entity.monster.Monster) && !authorized(c,u)) e.setCanceled(true);
    }
    @SubscribeEvent public void attack(net.minecraftforge.event.entity.player.AttackEntityEvent e) {
        if(!(e.getEntity() instanceof ServerPlayer p)) return;
        Claim c=at(p.serverLevel(),e.getTarget().blockPosition()); if(c==null) return;
        if(e.getTarget() instanceof ServerPlayer) { if(!c.pvp()) e.setCanceled(true); }
        else if(!(e.getTarget() instanceof net.minecraft.world.entity.monster.Monster) && !authorized(c,p.getUUID())) e.setCanceled(true);
    }
    @SubscribeEvent public void entityUse(PlayerInteractEvent.EntityInteract e) {
        if(e.getEntity() instanceof ServerPlayer p && !allowed(p,e.getTarget().blockPosition()) && !(e.getTarget() instanceof ServerPlayer)) e.setCanceled(true);
    }
    @SubscribeEvent public void fluid(BlockEvent.FluidPlaceBlockEvent e) {
        if(e.getLevel() instanceof ServerLevel l && protectedAt(l,e.getPos())) e.setCanceled(true);
    }
    @SubscribeEvent public void piston(net.minecraftforge.event.level.PistonEvent.Pre e) {
        if(!(e.getLevel() instanceof ServerLevel l)) return;
        // Conservative: prevent piston movement near a claimed boundary.
        for(int i=-13;i<=13;i++) if(protectedAt(l,e.getPos().relative(e.getDirection(),i))) { e.setCanceled(true); return; }
    }
    @SubscribeEvent public void commands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("claim").executes(c->buy(c.getSource().getPlayerOrException()))
            .then(Commands.literal("info").executes(c->{var p=c.getSource().getPlayerOrException(); var a=claim(p); return msg(p,a==null?"Chunk libre.":"Proprietaire : "+a.name()+" | PvP : "+(a.pvp()?"ON":"OFF"),1);}))
            .then(Commands.literal("pvp").then(Commands.literal("on").executes(c->pvp(c.getSource().getPlayerOrException(),true))).then(Commands.literal("off").executes(c->pvp(c.getSource().getPlayerOrException(),false))))
            .then(Commands.literal("list").executes(c->{var p=c.getSource().getPlayerOrException(); int n=0; for(var a:data(p.serverLevel()).claims.entrySet()) if(a.getValue().owner().equals(p.getUUID())) {msg(p,a.getKey(),1);n++;} return msg(p,"Total : "+n,1);}))
            .then(Commands.literal("trust").then(Commands.argument("joueur",EntityArgument.player()).executes(c->trust(c.getSource().getPlayerOrException(),EntityArgument.getPlayer(c,"joueur"),true))))
            .then(Commands.literal("untrust").then(Commands.argument("joueur",EntityArgument.player()).executes(c->trust(c.getSource().getPlayerOrException(),EntityArgument.getPlayer(c,"joueur"),false)))));
        e.getDispatcher().register(Commands.literal("unclaim").executes(c->remove(c.getSource().getPlayerOrException())));
    }
    @SubscribeEvent public void breaking(BlockEvent.BreakEvent e) { if(e.getPlayer() instanceof ServerPlayer p && !allowed(p,e.getPos())) {e.setCanceled(true);msg(p,"Chunk protege.",0);} }
    @SubscribeEvent public void placing(BlockEvent.EntityPlaceEvent e) { if(e.getLevel() instanceof ServerLevel l && !authorized(at(l,e.getPos()),actor(e.getEntity()))) e.setCanceled(true); }
    @SubscribeEvent public void multi(BlockEvent.EntityMultiPlaceEvent e) { if(e.getEntity() instanceof ServerPlayer p && e.getReplacedBlockSnapshots().stream().anyMatch(s->!allowed(p,s.getPos()))) e.setCanceled(true); }
    @SubscribeEvent public void interact(PlayerInteractEvent.RightClickBlock e) { if(e.getEntity() instanceof ServerPlayer p && !allowed(p,e.getPos())) {e.setCanceled(true);msg(p,"Chunk protege.",0);} }
    @SubscribeEvent public void explosion(ExplosionEvent.Detonate e) { if(e.getLevel() instanceof ServerLevel l) e.getAffectedBlocks().removeIf(p->data(l).claims.containsKey(key(l,p))); }
}
