/*
 * SPDX-License-Identifier: MIT
 * Original compact brass/deep-water theme. Market cells are views, not draggable slots.
 */
package dev.hariporter.amazingtrading.create;

import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

public class MarketShopScreen extends AbstractContainerScreen<MarketShopMenu> {
    private static final int BRASS=0xFFB38243, DARK=0xFF18262A, INSET=0xFF112023, SLOT=0xFF324649,
            HOVER=0xFF527270, TEXT=0xFFE3D9BE, LIME=0xFF98D5AC, LAYOUT=0xFF708985;
    private static final int GRID_X=8,GRID_Y=40,GRID_COLS=9,GRID_W=18;
    private int displayedPage,lastPageCount;

    public MarketShopScreen(MarketShopMenu menu,Inventory inv,Component title) {
        super(menu,inv,title);
        imageWidth=176;
        imageHeight=232;
    }

    @Override protected void init() {
        super.init();
        MarketPackets.askPage(menu.containerId,displayedPage);
    }

    @Override protected void renderBg(GuiGraphics gui,float partialTick,int mouseX,int mouseY) {
        final int lx=leftPos,ty=topPos;
        var data=menu.display();
        if(data.token()>0) {displayedPage=data.page();lastPageCount=data.pages();}
        gui.fill(lx,ty,lx+176,ty+232,BRASS);
        gui.fill(lx+1,ty+1,lx+175,ty+231,DARK);
        gui.fill(lx+5,ty+33,lx+171,ty+116,INSET);
        gui.fill(lx+5,ty+135,lx+171,ty+228,INSET);
        int over=marketCell(mouseX,mouseY);
        for(int row=0;row<MarketPackets.ROWS;row++) {
            int x=lx+GRID_X+GRID_W*(row%GRID_COLS);
            int y=ty+GRID_Y+GRID_W*(row/GRID_COLS);
            gui.fill(x-1,y-1,x+17,y+17,row==over?HOVER:SLOT);
            if(row>=data.contents().size())continue;
            var r=data.contents().get(row);
            gui.renderItem(r.preview(),x,y);
            if(r.quantity()>1) {
                String count=r.quantity()>999?"999+":Long.toString(r.quantity());
                gui.drawString(font,count,x+16-font.width(count),y+9,TEXT,true);
            }
        }
        for(int col=0;col<9;col++)for(int r=0;r<4;r++) {
            int x=lx+8+col*18,y=ty+(r==3?209:151+18*r);
            gui.fill(x-1,y-1,x+17,y+17,SLOT);
        }
        button(gui,8,119,42,132,Component.translatable("menu.amazingtradingneo.prev"),displayedPage>0);
        button(gui,59,119,117,132,Component.translatable("menu.amazingtradingneo.refresh"),true);
        button(gui,134,119,168,132,Component.translatable("menu.amazingtradingneo.next"),displayedPage+1<lastPageCount);
    }
    private void button(GuiGraphics gui,int x0,int y0,int x1,int y1,Component label,boolean active) {
        gui.fill(leftPos+x0,topPos+y0,leftPos+x1,topPos+y1,active?HOVER:SLOT);
        gui.drawString(font,label,leftPos+x0+(x1-x0-font.width(label))/2,topPos+y0+2,active?TEXT:LAYOUT,false);
    }
    @Override protected void renderLabels(GuiGraphics gui,int mx,int my) {
        var data=menu.display();
        gui.drawString(font,title,8,8,TEXT,false);
        String rs=font.plainSubstrByWidth(Component.translatable("menu.amazingtradingneo.wallet",data.wallet()).getString(),160);
        gui.drawString(font,rs,8,20,LIME,false);
        Component hint=data.token()>0?Component.translatable("menu.amazingtradingneo.page",data.page()+1,data.pages()):
                Component.translatable("menu.amazingtradingneo."+data.status());
        gui.drawString(font,font.plainSubstrByWidth(hint.getString(),160),8,138,TEXT,false);
    }
    @Override public void render(GuiGraphics gui,int mx,int my,float ticks){
        super.render(gui,mx,my,ticks);
        int row=marketCell(mx,my);
        if(row>=0 && row<menu.display().contents().size()) {
            var r=menu.display().contents().get(row);
            gui.renderComponentTooltip(font,List.of(r.preview().getHoverName(),
                    Component.translatable("menu.amazingtradingneo.cost",r.rp(),r.quantity()),
                    Component.translatable("menu.amazingtradingneo.hint")),mx,my);
        } else this.renderTooltip(gui,mx,my);
    }

    @Override public boolean mouseClicked(double x,double y,int button) {
        int sx=(int)Math.floor(x-leftPos),sy=(int)Math.floor(y-topPos);
        if(button==0 && sy>=119 && sy<132) {
            if(sx>=8&&sx<42&&displayedPage>0){MarketPackets.askPage(menu.containerId,displayedPage-1);return true;}
            if(sx>=59&&sx<117){MarketPackets.askPage(menu.containerId,displayedPage);return true;}
            if(sx>=134&&sx<168&&displayedPage+1<lastPageCount){MarketPackets.askPage(menu.containerId,displayedPage+1);return true;}
        }
        var data=menu.display();
        int row=marketCell(x,y);
        if((button==0||button==1)&&row>=0&&row<data.contents().size()&&data.token()>0) {
            var picked=data.contents().get(row);
            int n=button==0?1:(int)Math.min(64,Math.min(picked.quantity(),picked.preview().getMaxStackSize()));
            MarketPackets.buy(menu.containerId,data.token(),row,n);
            return true;
        }
        return super.mouseClicked(x,y,button);
    }
    private int marketCell(double x,double y) {
        int sx=(int)Math.floor(x-leftPos)-GRID_X,sy=(int)Math.floor(y-topPos)-GRID_Y;
        if(sx<0||sy<0||sx>=GRID_COLS*GRID_W||sy>=4*GRID_W)return -1;
        return (sy/GRID_W)*GRID_COLS+sx/GRID_W;
    }
    @EventBusSubscriber(modid=AmazingTradingNeoDraft.MOD_ID,bus=EventBusSubscriber.Bus.MOD,value=Dist.CLIENT)
    public static final class ClientBinding {
        @SubscribeEvent public static void menuScreens(RegisterMenuScreensEvent event) {
            event.register(AmazingTradingNeoDraft.shopMenuType(),MarketShopScreen::new);
        }
    }
}
