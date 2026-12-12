import type { Config } from "tailwindcss";

const config: Config = {
  content: [
    "./src/app/**/*.{js,ts,jsx,tsx,mdx}",
    "./src/components/**/*.{js,ts,jsx,tsx,mdx}",
    "./src/lib/**/*.{js,ts,jsx,tsx,mdx}",
  ],
  theme: {
    extend: {
      fontFamily: {
        sans: ["var(--font-sans)", "system-ui", "sans-serif"],
        mono: ["var(--font-mono)", "ui-monospace", "monospace"],
      },
      colors: {
        paper: {
          bg: "#f7f4ee",
          card: "#fdfbf7",
          raised: "#efe9df",
          ink: "#1f1b16",
          secondary: "#5e554a",
          muted: "#7b7266",
        },
        trust: {
          DEFAULT: "#1d4ed8",
          hover: "#1e40af",
          soft: "#eff6ff",
        },
      },
      transitionTimingFunction: {
        calm: "cubic-bezier(0.22, 1, 0.36, 1)",
      },
    },
  },
  plugins: [],
};

export default config;
