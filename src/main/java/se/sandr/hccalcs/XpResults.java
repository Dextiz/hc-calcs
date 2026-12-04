package se.sandr.hccalcs;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.UIManager;

final class XpResults
{
    static final String RATE = "GP/XP";
    static final String RATE_HINT = "Net GP per XP. Positive means profit. Negative means cost.";
    static final String PROFIT_PER_TRIP = "Profit per trip";
    static final String PROFIT_PER_TRIP_HINT = "Expected net GP across your selected herb patches.";
    static final int ROW_HEIGHT = 39;
    static final int LIST_HEIGHT = ROW_HEIGHT * 6 + 2;
    static final int HOURLY_ROW_HEIGHT = 53;
    static final Color GOLD = new Color(241, 199, 104);
    private static final Color PROFIT = new Color(151, 225, 165);
    private static final Color COST = new Color(255, 159, 162);
    private static final Color HOURLY = new Color(174, 202, 226);

    static final class HourlyEstimate
    {
        final double xp;
        final double buyCost;
        final double profit;
        final String basis;

        HourlyEstimate(double xp, double buyCost, double profit, String basis)
        {
            this.xp = xp;
            this.buyCost = buyCost;
            this.profit = profit;
            this.basis = basis;
        }
    }

    private static String compactXp(double xp)
    {
        if (xp >= 1_000_000) return UtilityCalculator.fmt(xp / 1_000_000) + "m";
        if (xp >= 1_000) return UtilityCalculator.fmt(xp / 1_000) + "k";
        return UtilityCalculator.fmt(xp);
    }

    private static String hourlyTooltip(String description, HourlyEstimate estimate)
    {
        String netLabel = !Double.isFinite(estimate.profit) ? "Net/h"
            : estimate.profit > 0 ? "Profit/h" : "Net cost/h";
        return "<html>" + tooltipText(description)
            + "<br>Buy cost/h · " + tooltipGp(estimate.buyCost)
            + "<br>" + netLabel + " · " + tooltipGp(Math.abs(estimate.profit))
            + "<br>" + tooltipText(estimate.basis) + "</html>";
    }

    private static String tooltipGp(double value)
    {
        return Double.isFinite(value) ? tooltipText(UtilityCalculator.gp(value)) : "—";
    }

    private static String tooltipText(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private XpResults() { }

    static String rate(double costPerXp)
    {
        if (!Double.isFinite(costPerXp)) return "—";
        if (costPerXp == 0) return "0gp";
        return (costPerXp < 0 ? "+" : "-") + UtilityCalculator.fmt(Math.abs(costPerXp)) + "gp";
    }

    static Color rateColor(double costPerXp, Color neutral)
    {
        if (!Double.isFinite(costPerXp) || costPerXp == 0) return neutral;
        return costPerXp < 0 ? PROFIT : COST;
    }

    static String tripProfit(double profit)
    {
        if (!Double.isFinite(profit)) return "—";
        double magnitude = Math.abs(profit);
        long gp = Math.round(magnitude);
        if (gp == 0) return "0gp";
        String amount = gp >= 1_000 ? Math.round(magnitude / 1_000) + "k" : gp + "gp";
        return (profit > 0 ? "+" : "-") + amount;
    }

    static JLabel rateHeader()
    {
        JLabel label = new JLabel(RATE, SwingConstants.RIGHT);
        label.setToolTipText(RATE_HINT);
        label.setBorder(BorderFactory.createEmptyBorder(4, 0, 2, 6));
        label.setMaximumSize(new Dimension(Integer.MAX_VALUE, label.getPreferredSize().height));
        return label;
    }

    static final class Cell extends JPanel
    {
        private final JLabel name = new JLabel();
        private final JLabel subtitle = new JLabel();
        private final JLabel value = new JLabel("", SwingConstants.RIGHT);
        private final JLabel hourlyLine = new JLabel();

        Cell()
        {
            super(new BorderLayout(8, 0));
            JPanel description = new JPanel(new BorderLayout());
            description.setOpaque(false);
            name.putClientProperty("html.disable", true);
            subtitle.putClientProperty("html.disable", true);
            description.add(name, BorderLayout.NORTH);
            JPanel lines = new JPanel(new BorderLayout());
            lines.setOpaque(false);
            lines.add(subtitle, BorderLayout.NORTH);
            lines.add(hourlyLine, BorderLayout.SOUTH);
            description.add(lines, BorderLayout.SOUTH);
            value.setFont(value.getFont().deriveFont(Font.BOLD));
            hourlyLine.setForeground(HOURLY);
            add(description, BorderLayout.CENTER);
            add(value, BorderLayout.EAST);
        }

        Cell render(JList<?> list, String title, String meta, Double gpPerXp, boolean best, boolean selected, boolean focused)
        {
            return render(list, title, meta, gpPerXp, best, selected, focused, null);
        }

        Cell render(JList<?> list, String title, String meta, Double gpPerXp, boolean best, boolean selected, boolean focused,
            HourlyEstimate hourly)
        {
            return render(list, title, meta, gpPerXp, gpPerXp == null ? "" : rate(gpPerXp), RATE, best, selected,
                focused, hourly);
        }

        Cell renderProfitPerTrip(JList<?> list, String title, String meta, double profit, boolean best, boolean selected,
            boolean focused)
        {
            return render(list, title, meta, -profit, tripProfit(profit), PROFIT_PER_TRIP, best, selected, focused, null);
        }

        private Cell render(JList<?> list, String title, String meta, Double cost, String displayedAmount, String metric,
            boolean best, boolean selected, boolean focused, HourlyEstimate hourly)
        {
            String xpHour = hourly == null ? null : compactXp(hourly.xp);
            name.setText(title);
            subtitle.setText(best ? "Best · " + meta : meta);
            subtitle.setVisible(!meta.isEmpty());
            hourlyLine.setText(xpHour == null ? "" : "Avg. XP/h " + xpHour);
            hourlyLine.setVisible(xpHour != null);
            value.setText(displayedAmount);
            value.setVisible(cost != null);
            setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            Color foreground = selected ? list.getSelectionForeground() : list.getForeground();
            name.setForeground(foreground);
            subtitle.setForeground(best ? GOLD : foreground);
            value.setForeground(cost == null ? foreground : rateColor(cost, foreground));
            setBorder(BorderFactory.createCompoundBorder(focused ? UIManager.getBorder("List.focusCellHighlightBorder")
                : BorderFactory.createEmptyBorder(1, 1, 1, 1), BorderFactory.createEmptyBorder(3, 4, 3, 4)));
            String description = title + (cost == null ? "" : " · " + displayedAmount + " " + metric);
            setToolTipText(hourly == null ? description : hourlyTooltip(description, hourly));
            getAccessibleContext().setAccessibleName((best ? "Best " + metric + " · " : "")
                + (meta.isEmpty() ? description : description + " · " + meta)
                + (xpHour == null ? "" : " · Estimated " + xpHour + " XP/h"));
            return this;
        }
    }
}
