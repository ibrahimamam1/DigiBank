import { create } from "zustand";

export type UserRole = "CUSTOMER" | "COMPLIANCE_OFFICER" | "ADMIN";
export type PortalView = "CUSTOMER" | "COMPLIANCE";

export interface UserProfile {
  id: string;
  email: string;
  fullName: string;
  role: UserRole;
}

interface AuthState {
  accessToken: string | null;
  user: UserProfile | null;
  activePortal: PortalView;
  bootstrapped: boolean;
  setSession: (accessToken: string, user: UserProfile) => void;
  setActivePortal: (portal: PortalView) => void;
  markBootstrapped: () => void;
  clearSession: () => void;
}

export const useAuthStore = create<AuthState>((set) => ({
  accessToken: null,
  user: null,
  activePortal: "CUSTOMER",
  bootstrapped: false,
  setSession: (accessToken, user) =>
    set({
      accessToken,
      user,
      activePortal: user.role === "COMPLIANCE_OFFICER" ? "COMPLIANCE" : "CUSTOMER",
      bootstrapped: true,
    }),
  setActivePortal: (activePortal) => set({ activePortal }),
  markBootstrapped: () => set({ bootstrapped: true }),
  clearSession: () =>
    set({
      accessToken: null,
      user: null,
      activePortal: "CUSTOMER",
      bootstrapped: true,
    }),
}));
